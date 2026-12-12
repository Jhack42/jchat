import { getFrontendOrigin, proxyAuthRequest } from "../_backend";

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null;
}

function stringValue(...values: unknown[]): string | undefined {
  return values.find(
    (value): value is string => typeof value === "string" && value.trim().length > 0,
  );
}

function stringErrors(value: unknown): Record<string, string> | undefined {
  if (!isRecord(value)) return undefined;

  const entries = Object.entries(value).filter(
    (entry): entry is [string, string] => typeof entry[1] === "string",
  );
  return entries.length > 0 ? Object.fromEntries(entries) : undefined;
}

export async function POST(request: Request) {
  let payload: unknown;

  try {
    payload = await request.json();
  } catch (error) {
    if (error instanceof SyntaxError) {
      return Response.json(
        { success: false, message: "La solicitud no contiene JSON válido." },
        { status: 400 },
      );
    }

    throw error;
  }

  if (
    !isRecord(payload) ||
    typeof payload.username !== "string" ||
    typeof payload.email !== "string" ||
    typeof payload.password !== "string" ||
    typeof payload.terms !== "boolean" ||
    !payload.username.trim() ||
    !payload.email.trim() ||
    !payload.password
  ) {
    return Response.json(
      { success: false, message: "Completa correctamente todos los campos." },
      { status: 400 },
    );
  }

  const backendResponse = await proxyAuthRequest("register", {
    username: payload.username.trim(),
    email: payload.email.trim(),
    password: payload.password,
    terms: payload.terms,
  }, {
    frontendOrigin: getFrontendOrigin(request),
    timeoutMs: 130_000,
  });

  let backendBody: unknown;
  try {
    backendBody = await backendResponse.json();
  } catch (error) {
    if (error instanceof SyntaxError) {
      return Response.json(
        {
          success: false,
          message: `El backend devolvió una respuesta no válida (HTTP ${backendResponse.status}).`,
        },
        { status: 502, headers: { "Cache-Control": "no-store" } },
      );
    }

    throw error;
  }

  const body = isRecord(backendBody) ? backendBody : {};
  const errors = stringErrors(body.errors);
  const message =
    stringValue(
      backendBody,
      body.message,
      body.detail,
      body.details,
      body.error,
    ) ??
    (errors
      ? Object.values(errors).join(" ")
      : backendResponse.ok
        ? "Registro procesado. Revisa el estado del correo de verificación."
        : `El backend rechazó el registro (HTTP ${backendResponse.status}).`);

  return Response.json(
    {
      success:
        typeof body.success === "boolean" ? body.success : backendResponse.ok,
      message,
      ...(errors ? { errors } : {}),
      ...(typeof body.emailSent === "boolean"
        ? { emailSent: body.emailSent }
        : {}),
      ...(body.emailStatus === "sent" ||
      body.emailStatus === "failed" ||
      body.emailStatus === "unknown"
        ? { emailStatus: body.emailStatus }
        : {}),
      ...(body.accountStatus === "created" ||
      body.accountStatus === "verification_pending"
        ? { accountStatus: body.accountStatus }
        : {}),
      ...(typeof body.notificationTitle === "string"
        ? { notificationTitle: body.notificationTitle }
        : {}),
      ...(typeof body.emailError === "string"
        ? { emailError: body.emailError }
        : {}),
      ...(typeof body.devToken === "string" ? { devToken: body.devToken } : {}),
    },
    {
      status: backendResponse.status,
      headers: { "Cache-Control": "no-store" },
    },
  );
}
