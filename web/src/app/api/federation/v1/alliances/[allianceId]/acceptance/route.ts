import { proxyFederationRequest } from "../../../_backend";

export async function POST(
  request: Request,
  context: { params: Promise<{ allianceId: string }> },
) {
  const { allianceId } = await context.params;
  if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(allianceId)) {
    return Response.json(
      { success: false, message: "El identificador de alianza no es válido." },
      { status: 400, headers: { "Cache-Control": "no-store" } },
    );
  }

  return proxyFederationRequest(
    request,
    `/api/federation/v1/alliances/${allianceId}/acceptance`,
    "POST",
  );
}
