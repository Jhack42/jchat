import { proxyAuthRequest } from "../../_backend";
import type { NextRequest } from "next/server";

export async function POST(request: NextRequest) {
  const pollSecret = request.cookies.get("jchat_qr_poll")?.value;

  if (!pollSecret) {
    console.warn("[QR] exchange sin secreto de consulta");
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

  const logChallengeId = payload.challengeId.slice(0, 8);
  console.info(`[QR:${logChallengeId}] exchange recibido`, {
    hasPollSecret: true,
  });
  const backendResponse = await proxyAuthRequest("qr/exchange", payload, {
    qrPollSecret: pollSecret,
    forwardCookies: true,
  });
  const setCookieNames = backendResponse.headers
    .getSetCookie()
    .map((cookie) => cookie.split("=", 1)[0]);
  console.info(`[QR:${logChallengeId}] respuesta exchange`, {
    httpStatus: backendResponse.status,
    ok: backendResponse.ok,
    setCookieNames,
  });
  if (!backendResponse.ok) return backendResponse;

  const headers = new Headers(backendResponse.headers);
  headers.append(
    "Set-Cookie",
    `jchat_qr_poll=; Path=/api/auth/qr; Max-Age=0; HttpOnly; SameSite=Strict${process.env.NODE_ENV === "production" ? "; Secure" : ""}`,
  );
  return new Response(backendResponse.body, {
    status: backendResponse.status,
    headers,
  });
}
