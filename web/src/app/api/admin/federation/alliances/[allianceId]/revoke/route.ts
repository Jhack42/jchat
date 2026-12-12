import { proxyAdminRequest } from "../../../../_backend";

const UUID_PATTERN =
  /^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;
const REASONS = new Set(["ADMIN_REVOKED", "POLICY_CHANGE", "SECURITY_CONCERN"]);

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
  if (
    typeof payload !== "object" ||
    payload === null ||
    !("reasonCode" in payload) ||
    typeof payload.reasonCode !== "string" ||
    !REASONS.has(payload.reasonCode)
  ) {
    return Response.json(
      { success: false, message: "El motivo de revocación no es válido." },
      { status: 400, headers: { "Cache-Control": "no-store" } },
    );
  }

  return proxyAdminRequest(
    request,
    `/api/admin/federation/alliances/${allianceId}/revoke`,
    "POST",
    payload,
  );
}
