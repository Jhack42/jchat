import { proxyIdentityRequest } from "../../../auth/_backend";

export async function POST(request: Request) {
  let payload: unknown;
  try {
    payload = await request.json();
  } catch {
    return Response.json(
      { success: false, message: "Solicitud de token Realtime inválida." },
      { status: 400, headers: { "Cache-Control": "no-store" } },
    );
  }
  if (
    typeof payload !== "object"
    || payload === null
    || !("deviceId" in payload)
    || typeof payload.deviceId !== "string"
  ) {
    return Response.json(
      { success: false, message: "Identificador de dispositivo requerido." },
      { status: 400, headers: { "Cache-Control": "no-store" } },
    );
  }
  return proxyIdentityRequest(
    request,
    `/api/identities/devices/${encodeURIComponent(payload.deviceId)}/realtime-token`,
    {},
  );
}
