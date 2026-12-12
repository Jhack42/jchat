import { proxyAdminRequest } from "../../../../_backend";

const UUID_PATTERN =
  /^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;

export async function POST(
  request: Request,
  context: { params: Promise<{ allianceId: string }> },
) {
  const { allianceId } = await context.params;
  if (!UUID_PATTERN.test(allianceId)) {
    return Response.json(
      { success: false, message: "Identificador de alianza inválido." },
      { status: 400, headers: { "Cache-Control": "no-store" } },
    );
  }
  return proxyAdminRequest(
    request,
    `/api/admin/federation/alliances/${allianceId}/accept`,
    "POST",
  );
}
