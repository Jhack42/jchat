import { proxyAdminRequest } from "../../_backend";

export async function POST(request: Request) {
  const contentLength = Number(request.headers.get("content-length"));
  if (Number.isFinite(contentLength) && contentLength > 90 * 1024 * 1024) {
    return Response.json(
      { success: false, message: "El archivo de respaldo supera el tamaño permitido." },
      { status: 413, headers: { "Cache-Control": "no-store" } },
    );
  }

  let payload: unknown;
  try {
    payload = await request.json();
  } catch (error) {
    if (error instanceof SyntaxError) {
      return Response.json(
        { success: false, message: "El cuerpo de la solicitud no es JSON válido." },
        { status: 400, headers: { "Cache-Control": "no-store" } },
      );
    }
    throw error;
  }

  return proxyAdminRequest(
    request,
    "/api/admin/configuration-backup/import",
    "POST",
    payload,
    120_000,
  );
}
