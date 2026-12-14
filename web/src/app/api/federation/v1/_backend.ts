import { resolveNginxBackendUrl } from "../../../../lib/nginxBackendUrl";

function errorResponse(message: string, status: number) {
  return Response.json(
    { success: false, message },
    { status, headers: { "Cache-Control": "no-store" } },
  );
}

export async function proxyFederationRequest(
  request: Request,
  path: string,
  method: "GET" | "POST",
) {
  const resolvedBackendUrl = resolveNginxBackendUrl(path);
  if (!resolvedBackendUrl.ok) {
    return errorResponse(
      resolvedBackendUrl.reason === "missing"
        ? "Falta configurar NGINX_API_URL en el servidor web."
        : "NGINX_API_URL o la ruta del backend no es válida.",
      500,
    );
  }
  const backendUrl = resolvedBackendUrl.url;

  const headers = new Headers({
    Accept: request.headers.get("accept") ?? "*/*",
  });
  const requestUrl = new URL(request.url);
  const forwardedHost = request.headers.get("x-forwarded-host")?.split(",", 1)[0].trim();
  const host = forwardedHost || request.headers.get("host") || requestUrl.host;
  const forwardedProto = request.headers.get("x-forwarded-proto")?.split(",", 1)[0].trim();
  const protocol =
    forwardedProto === "http" || forwardedProto === "https"
      ? forwardedProto
      : requestUrl.protocol.slice(0, -1);
  headers.set("X-Forwarded-Host", host);
  headers.set("X-Forwarded-Proto", protocol);
  const contentType = request.headers.get("content-type");
  if (contentType) headers.set("Content-Type", contentType);

  let backendResponse: Response;
  try {
    backendResponse = await fetch(backendUrl, {
      method,
      headers,
      body: method === "POST" ? await request.arrayBuffer() : undefined,
      cache: "no-store",
      signal: AbortSignal.timeout(30_000),
    });
  } catch (error) {
    if (error instanceof TypeError) {
      return errorResponse("No se pudo conectar con el servidor de identidad.", 502);
    }
    if (error instanceof Error && error.name === "TimeoutError") {
      return errorResponse("El servidor de identidad tardó demasiado en responder.", 504);
    }
    throw error;
  }

  const responseHeaders = new Headers();
  for (const headerName of [
    "cache-control",
    "content-disposition",
    "content-type",
    "x-content-type-options",
  ]) {
    const value = backendResponse.headers.get(headerName);
    if (value) responseHeaders.set(headerName, value);
  }
  const bodylessStatus = [204, 205, 304].includes(backendResponse.status);
  return new Response(
    bodylessStatus ? null : await backendResponse.arrayBuffer(),
    { status: backendResponse.status, headers: responseHeaders },
  );
}
