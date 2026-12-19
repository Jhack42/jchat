import { proxyAuthRequest } from "../../_backend";
import type { NextRequest } from "next/server";

export async function POST(request: NextRequest) {
  const pollSecret = request.cookies.get("jchat_qr_poll")?.value?.trim();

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

  if (
    typeof payload !== "object"
    || payload === null
    || !("challengeId" in payload)
    || typeof payload.challengeId !== "string"
    || payload.challengeId.trim() === ""
  ) {
    return Response.json(
      { success: false, message: "Solicitud QR inválida." },
      { status: 400, headers: { "Cache-Control": "no-store" } },
    );
  }

  console.info(`[QR:${payload.challengeId.slice(0, 8)}] status recibido`, {
    hasPollSecret: true,
  });
  return proxyAuthRequest("qr/status", payload, {
    qrPollSecret: pollSecret,
    timeoutMs: 10_000,
  });
}
