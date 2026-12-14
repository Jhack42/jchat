import { proxyAdminRequest } from "../../../_backend";

const UUID_PATTERN =
  /^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;

export async function GET(
  request: Request,
  context: { params: Promise<{ connectionId: string }> },
) {
  const { connectionId } = await context.params;
  if (!UUID_PATTERN.test(connectionId)) {
    return Response.json(
      { success: false, message: "Identificador de conexión inválido." },
      { status: 400, headers: { "Cache-Control": "no-store" } },
    );
  }
  return proxyAdminRequest(
    request,
    `/api/admin/realtime/connections/${connectionId}`,
    "GET",
  );
}
