import "server-only";

export type SetupStatus = {
  registrationOpen: boolean;
  qrLoginEnabled: boolean;
  googleLoginEnabled?: boolean;
};

type SetupStatusResult =
  | { ok: true; status: SetupStatus }
  | { ok: false; httpStatus: 500 | 502 | 504; message: string };

function isSetupStatus(value: unknown): value is SetupStatus {
  return (
    typeof value === "object" &&
    value !== null &&
    "registrationOpen" in value &&
    typeof value.registrationOpen === "boolean" &&
    "qrLoginEnabled" in value &&
    typeof value.qrLoginEnabled === "boolean" &&
    (!("googleLoginEnabled" in value) ||
      typeof value.googleLoginEnabled === "boolean")
  );
}

export async function getSetupStatus(): Promise<SetupStatusResult> {
  const backendBaseUrl = process.env.BACKEND_API_URL;
  if (!backendBaseUrl) {
    return {
      ok: false,
      httpStatus: 500,
      message: "Falta configurar BACKEND_API_URL en el servidor web.",
    };
  }

  let backendUrl: URL;
  try {
    backendUrl = new URL("/api/auth/setup/status", backendBaseUrl);
  } catch {
    return {
      ok: false,
      httpStatus: 500,
      message: "BACKEND_API_URL no es una URL válida.",
    };
  }

  if (
    !["http:", "https:"].includes(backendUrl.protocol) ||
    backendUrl.username ||
    backendUrl.password
  ) {
    return {
      ok: false,
      httpStatus: 500,
      message: "BACKEND_API_URL debe ser una URL HTTP o HTTPS válida.",
    };
  }

  let response: Response;
  try {
    response = await fetch(backendUrl, {
      headers: { Accept: "application/json" },
      cache: "no-store",
      signal: AbortSignal.timeout(5_000),
    });
  } catch (error) {
    if (error instanceof TypeError) {
      return {
        ok: false,
        httpStatus: 502,
        message: "No se pudo consultar el estado inicial del servidor.",
      };
    }
    if (error instanceof Error && error.name === "TimeoutError") {
      return {
        ok: false,
        httpStatus: 504,
        message: "El servidor tardó demasiado en responder.",
      };
    }
    throw error;
  }

  if (!response.ok) {
    return {
      ok: false,
      httpStatus: 502,
      message: "No se pudo consultar el estado inicial del servidor.",
    };
  }

  let body: unknown;
  try {
    body = await response.json();
  } catch (error) {
    if (error instanceof SyntaxError) {
      return {
        ok: false,
        httpStatus: 502,
        message: "El servidor devolvió un estado inicial inválido.",
      };
    }
    throw error;
  }

  if (!isSetupStatus(body)) {
    return {
      ok: false,
      httpStatus: 502,
      message: "El servidor devolvió un estado inicial inválido.",
    };
  }

  return { ok: true, status: body };
}
