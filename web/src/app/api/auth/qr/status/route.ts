import { proxyAuthRequest } from "../../_backend";
import type { NextRequest } from "next/server";

export async function POST(request: NextRequest) {
  const pollSecret = request.cookies.get("jchat_qr_poll")?.value;

  if (!pollSecret) {
    return Response.json(
      { success: false, message: "El desafío QR ya no está disponible. Genera uno nuevo." },
      { status: 401, headers: { "Cache-Control": "no-store" } },
    );
  }

  let payload: unknown;
  try {
    payload = await request.json();
  } catch (error) {
    if (error instanceof SyntaxError) {
      return Response.json(
        { success: false, message: "Solicitud QR inválida." },
        { status: 400, headers: { "Cache-Control": "no-store" } },
      );
    }
    throw error;
  }

  return proxyAuthRequest("qr/status", payload, { qrPollSecret: pollSecret });
}
