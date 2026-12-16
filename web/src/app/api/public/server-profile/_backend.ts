import { resolveNginxBackendUrl } from "../../../../lib/nginxBackendUrl";

function errorResponse(message: string, status: number) {
  return Response.json(
    { success: false, message },
    { status, headers: { "Cache-Control": "no-store" } },
  );
}

export async function proxyPublicServerProfileRequest(
  request: Request,
  path: string,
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

  let backendResponse: Response;
  try {
    backendResponse = await fetch(resolvedBackendUrl.url, {
      headers: { Accept: request.headers.get("accept") ?? "*/*" },
      cache: "no-store",
      signal: AbortSignal.timeout(10_000),
    });
  } catch (error) {
    if (error instanceof TypeError) {
      return errorResponse("No se pudo conectar con el servidor.", 502);
    }
    if (error instanceof Error && error.name === "TimeoutError") {
      return errorResponse("El servidor tardó demasiado en responder.", 504);
    }
    throw error;
  }

  const responseHeaders = new Headers({ "Cache-Control": "no-store" });
  for (const headerName of [
    "content-type",
    "content-disposition",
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
