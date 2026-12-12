function errorResponse(message: string, status: number) {
  return Response.json(
    { success: false, message },
    { status, headers: { "Cache-Control": "no-store" } },
  );
}

function resolveBackendUrl(path: string): URL | Response {
  const backendBaseUrl = process.env.BACKEND_API_URL;
  if (!backendBaseUrl) {
    return errorResponse("Falta configurar BACKEND_API_URL en el servidor web.", 500);
  }

  let backendUrl: URL;
  try {
    backendUrl = new URL(path, backendBaseUrl);
  } catch {
    return errorResponse("BACKEND_API_URL no es una URL válida.", 500);
  }

  if (
    !["http:", "https:"].includes(backendUrl.protocol) ||
    backendUrl.username ||
    backendUrl.password
  ) {
    return errorResponse("BACKEND_API_URL debe ser una URL HTTP o HTTPS válida.", 500);
  }

  return backendUrl;
}

function getRequestOrigins(request: Request): Set<string> {
  const requestUrl = new URL(request.url);
  const origins = new Set([requestUrl.origin]);
  const forwardedProtocol = request.headers
    .get("x-forwarded-proto")
    ?.split(",", 1)[0]
    .trim()
    .toLowerCase();
  const protocol =
    forwardedProtocol === "http" || forwardedProtocol === "https"
      ? forwardedProtocol
      : requestUrl.protocol.slice(0, -1);

  for (const headerName of ["x-forwarded-host", "host"]) {
    const host = request.headers
      .get(headerName)
      ?.split(",", 1)[0]
      .trim();
    if (!host || /[/?#@\s]/.test(host)) continue;

    try {
      const candidate = new URL(`${protocol}://${host}`);
      if (candidate.host.toLowerCase() === host.toLowerCase()) {
        origins.add(candidate.origin);
      }
    } catch {
      continue;
    }
  }

  return origins;
}

function isSameOriginRequest(request: Request): boolean {
  const source = request.headers.get("origin") ?? request.headers.get("referer");
  if (!source) return false;

  try {
    const sourceUrl = new URL(source);
    return (
      ["http:", "https:"].includes(sourceUrl.protocol) &&
      !sourceUrl.username &&
      !sourceUrl.password &&
      getRequestOrigins(request).has(sourceUrl.origin)
    );
  } catch {
    return false;
  }
}

export async function proxyAdminRequest(
  request: Request,
  path: string,
  method: "GET" | "PUT" | "POST" | "PATCH" | "DELETE",
  payload?: unknown,
  timeoutMs = 15_000,
) {
  if (method !== "GET" && !isSameOriginRequest(request)) {
    return errorResponse("Origen de solicitud no permitido.", 403);
  }

  const backendUrl = resolveBackendUrl(path);
  if (backendUrl instanceof Response) return backendUrl;

  const headers: Record<string, string> = {
    Accept: "application/json",
    Cookie: request.headers.get("cookie") ?? "",
  };
  if (path === "/api/admin/federation/alliances/propose") {
    headers["X-JChat-Backend-Origin"] = backendUrl.origin;
  }
  if (payload !== undefined) {
    headers["Content-Type"] = "application/json";
  }

  let backendResponse: Response;
  try {
    backendResponse = await fetch(backendUrl, {
      method,
      headers,
      body: payload === undefined ? undefined : JSON.stringify(payload),
      cache: "no-store",
      signal: AbortSignal.timeout(timeoutMs),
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

  const responseBody = await backendResponse.arrayBuffer();
  const responseHeaders = new Headers({ "Cache-Control": "no-store" });
  for (const headerName of [
    "content-type",
    "content-language",
    "content-disposition",
    "retry-after",
    "www-authenticate",
  ]) {
    const value = backendResponse.headers.get(headerName);
    if (value) responseHeaders.set(headerName, value);
  }
  const bodylessStatus = [204, 205, 304].includes(backendResponse.status);
  return new Response(bodylessStatus ? null : responseBody, {
    status: backendResponse.status,
    headers: responseHeaders,
  });
}
