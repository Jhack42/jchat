import { proxyIdentityRequest } from "../../../../auth/_backend";

export async function POST(request: Request) {
  let payload: unknown;
  try {
    payload = await request.json();
  } catch {
    return Response.json(
      { success: false, message: "Confirmación de dispositivo inválida." },
      { status: 400, headers: { "Cache-Control": "no-store" } },
    );
  }
  return proxyIdentityRequest(
    request,
    "/api/identities/devices/web/register/confirm",
    payload,
    true,
  );
}
