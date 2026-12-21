import { resolveNginxBackendUrl } from "../../../lib/nginxBackendUrl";

type ProxyOptions = {
  forwardCookies?: boolean;
  frontendOrigin?: string;
  cookieHeader?: string;
  qrPollSecret?: string;
  qrDeviceName?: string;
  qrBrowserGeneration?: string;
  timeoutMs?: number;
};

function errorResponse(message: string, status: number) {
  return Response.json(
    { success: false, message },
    { status, headers: { "Cache-Control": "no-store" } },
  );
}

export function getFrontendOrigin(request: Request): string {
  for (const candidate of [
    request.headers.get("origin"),
    request.headers.get("referer"),
  ]) {
    if (!candidate) continue;

    try {
      const url = new URL(candidate);
      if (
        ["http:", "https:"].includes(url.protocol) &&
        !url.username &&
        !url.password
      ) {
        return url.origin;
      }
    } catch {
      continue;
    }
  }

  const forwardedHost = request.headers
    .get("x-forwarded-host")
    ?.split(",", 1)[0]
    .trim();
  if (
    forwardedHost &&
    !/[/?#@\s]/.test(forwardedHost)
  ) {
    const forwardedProtocol =
      request.headers
        .get("x-forwarded-proto")
        ?.split(",", 1)[0]
        .trim()
        .toLowerCase() ?? new URL(request.url).protocol.slice(0, -1);
    if (["http", "https"].includes(forwardedProtocol)) {
      try {
        return new URL(`${forwardedProtocol}://${forwardedHost}`).origin;
      } catch {
        return new URL(request.url).origin;
      }
    }
  }

  return new URL(request.url).origin;
}

function resolveBackendUrl(
  endpoint:
    | "login"
    | "logout"
    | "register"
    | "verify-email"
    | "resend-verification"
    | "google/redirect"
    | "google/callback"
    | "qr/start"
    | "qr/status"
    | "qr/exchange"
    | "revocation/ack"
    | "check",
): URL | Response {
  const resolvedBackendUrl = resolveNginxBackendUrl(
    `/api/auth/${endpoint}`,
  );
  if (!resolvedBackendUrl.ok) {
    return errorResponse(
      resolvedBackendUrl.reason === "missing"
        ? "Falta configurar NGINX_API_URL en el servidor web."
        : "NGINX_API_URL no es una URL HTTP o HTTPS válida.",
      500,
    );
  }
  return resolvedBackendUrl.url;
}

export async function proxyAuthRequest(
  endpoint:
    | "login"
    | "logout"
    | "register"
    | "verify-email"
    | "resend-verification"
    | "qr/start"
    | "qr/status"
    | "qr/exchange"
    | "revocation/ack",
  payload: unknown,
  options: ProxyOptions = {},
) {
  const backendUrl = resolveBackendUrl(endpoint);
  if (backendUrl instanceof Response) return backendUrl;

  let backendResponse: Response;
  try {
    const headers: Record<string, string> = {
      Accept: "application/json",
      "Content-Type": "application/json",
    };
    if (options.frontendOrigin) {
      headers["X-Frontend-Origin"] = options.frontendOrigin;
    }
    if (options.cookieHeader) {
      headers.Cookie = options.cookieHeader;
    }
    if (options.qrPollSecret) {
      headers["X-QR-Poll-Secret"] = options.qrPollSecret;
    }
    if (options.qrDeviceName) {
      headers["X-QR-Device-Name"] = options.qrDeviceName;
    }
    if (options.qrBrowserGeneration) {
      headers["X-QR-Browser-Generation"] = options.qrBrowserGeneration;
    }

    backendResponse = await fetch(backendUrl, {
      method: "POST",
      headers,
      body: JSON.stringify(payload),
      cache: "no-store",
      signal: AbortSignal.timeout(options.timeoutMs ?? 10_000),
    });
    console.info(`[Auth] proxy POST ${endpoint}`, {
      nginxOrigin: backendUrl.origin,
      backendPath: backendUrl.pathname,
      httpStatus: backendResponse.status,
    });
  } catch (error) {
    if (error instanceof TypeError) {
      return errorResponse(
        "No se pudo conectar con el servidor de autenticación.",
        502,
      );
    }

    if (error instanceof Error && error.name === "TimeoutError") {
      return errorResponse(
        "El servidor de autenticación tardó demasiado en responder.",
        504,
      );
    }

    throw error;
  }

  const responseText = await backendResponse.text();
  let responseBody: unknown;
  try {
    responseBody = JSON.parse(responseText);
  } catch (error) {
    if (error instanceof SyntaxError) {
      return Response.json(
        {
          success: false,
          message:
            responseText.trim() ||
            backendResponse.statusText ||
            String(backendResponse.status),
        },
        {
          status: backendResponse.status,
          headers: { "Cache-Control": "no-store" },
        },
      );
    }

    throw error;
  }

  const response = Response.json(responseBody, {
    status: backendResponse.status,
    headers: { "Cache-Control": "no-store" },
  });

  if (options.forwardCookies && backendResponse.ok) {
    for (const cookie of backendResponse.headers.getSetCookie()) {
      response.headers.append("Set-Cookie", cookie);
    }
  }

  return response;
}

export async function proxyGoogleRequest(
  request: Request,
  endpoint: "redirect" | "callback",
  frontendOrigin?: string,
) {
  const backendUrl = resolveBackendUrl(`google/${endpoint}`);
  if (backendUrl instanceof Response) return backendUrl;

  if (endpoint === "redirect") {
    backendUrl.searchParams.set("frontend_url", frontendOrigin ?? getFrontendOrigin(request));
  } else {
    const requestUrl = new URL(request.url);
    for (const key of ["code", "state", "error"]) {
      const value = requestUrl.searchParams.get(key);
      if (value !== null) backendUrl.searchParams.set(key, value);
    }
  }

  const headers: Record<string, string> = {
    Accept: "application/json, text/plain, text/html",
  };
  if (endpoint === "callback") {
    headers.Cookie = request.headers.get("cookie") ?? "";
  }

  let backendResponse: Response;
  try {
    backendResponse = await fetch(backendUrl, {
      method: "GET",
      headers,
      cache: "no-store",
      redirect: "manual",
      signal: AbortSignal.timeout(20_000),
    });
  } catch (error) {
    if (error instanceof TypeError) {
      return errorResponse("No se pudo conectar con el servidor de autenticación.", 502);
    }
    if (error instanceof Error && error.name === "TimeoutError") {
      return errorResponse("El servidor de autenticación tardó demasiado en responder.", 504);
    }
    throw error;
  }

  const responseHeaders = new Headers({ "Cache-Control": "no-store" });
  const contentType = backendResponse.headers.get("content-type");
  const location = backendResponse.headers.get("location");
  if (contentType) responseHeaders.set("Content-Type", contentType);
  if (location) responseHeaders.set("Location", location);
  for (const cookie of backendResponse.headers.getSetCookie()) {
    responseHeaders.append("Set-Cookie", cookie);
  }

  return new Response(await backendResponse.arrayBuffer(), {
    status: backendResponse.status,
    headers: responseHeaders,
  });
}

export async function proxyIdentityRequest(
  request: Request,
  backendPath: string,
  payload: unknown,
  forwardCookies = false,
  method: "GET" | "POST" = "POST",
) {
  const resolvedBackendUrl = resolveNginxBackendUrl(backendPath);
  if (!resolvedBackendUrl.ok) {
    return Response.json(
      {
        success: false,
        message: resolvedBackendUrl.reason === "missing"
          ? "Falta configurar NGINX_API_URL en el servidor web."
          : "NGINX_API_URL no es una URL HTTP o HTTPS válida.",
      },
      { status: 500, headers: { "Cache-Control": "no-store" } },
    );
  }

  let backendResponse: Response;
  try {
    const headers: Record<string, string> = {
      Accept: "application/json",
      "Content-Type": "application/json",
    };
    const authorization = request.headers.get("authorization");
    const cookie = request.headers.get("cookie");
    if (authorization) headers.Authorization = authorization;
    if (cookie) headers.Cookie = cookie;

    backendResponse = await fetch(resolvedBackendUrl.url, {
      method,
      headers,
      body: method === "POST" ? JSON.stringify(payload) : undefined,
      cache: "no-store",
      signal: AbortSignal.timeout(10_000),
    });
  } catch (error) {
    if (error instanceof Error && error.name === "TimeoutError") {
      return Response.json(
        { success: false, message: "El servidor de identidad tardó demasiado en responder." },
        { status: 504, headers: { "Cache-Control": "no-store" } },
      );
    }
    return Response.json(
      { success: false, message: "No se pudo conectar con el servidor de identidad." },
      { status: 502, headers: { "Cache-Control": "no-store" } },
    );
  }

  const responseHeaders = new Headers({
    "Cache-Control": "no-store",
  });
  if (forwardCookies) {
    for (const cookie of backendResponse.headers.getSetCookie()) {
      responseHeaders.append("Set-Cookie", cookie);
    }
  }
  let body: unknown;
  try {
    body = await backendResponse.json();
  } catch {
    body = {
      success: false,
      message: backendResponse.statusText || "Respuesta inválida del servidor de identidad.",
    };
  }
  return Response.json(body, {
    status: backendResponse.status,
    headers: responseHeaders,
  });
}

export async function proxyAuthGetRequest(
  endpoint: "verify-email" | "check",
  params: URLSearchParams,
  cookieHeader?: string,
) {
  const backendUrl = resolveBackendUrl(endpoint);
  if (backendUrl instanceof Response) return backendUrl;
  params.forEach((value, key) => backendUrl.searchParams.set(key, value));

  const headers: Record<string, string> = { Accept: "application/json" };
  if (cookieHeader) {
    headers.Cookie = cookieHeader;
  }

  let backendResponse: Response;
  try {
    backendResponse = await fetch(backendUrl, {
      method: "GET",
      headers,
      cache: "no-store",
      signal: AbortSignal.timeout(10_000),
    });
  } catch (error) {
    if (error instanceof TypeError) {
      return errorResponse(
        "No se pudo conectar con el servidor de autenticación.",
        502,
      );
    }

    if (error instanceof Error && error.name === "TimeoutError") {
      return errorResponse(
        "El servidor de autenticación tardó demasiado en responder.",
        504,
      );
    }

    throw error;
  }

  let responseBody: unknown;
  try {
    responseBody = await backendResponse.json();
  } catch (error) {
    if (error instanceof SyntaxError) {
      return errorResponse(
        "El servidor de autenticación devolvió una respuesta inválida.",
        502,
      );
    }

    throw error;
  }

  return Response.json(responseBody, {
    status: backendResponse.status,
    headers: { "Cache-Control": "no-store" },
  });
}
