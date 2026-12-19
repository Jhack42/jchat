import { proxyAuthRequest } from "../../_backend";
import { randomUUID } from "node:crypto";
import type { NextRequest } from "next/server";

type StartedChallenge = {
  challengeId: string;
  secret: string;
  browserSecret: string;
  expiresAt: number;
};

function isStartedChallenge(value: unknown): value is StartedChallenge {
  return (
    typeof value === "object" &&
    value !== null &&
    "challengeId" in value &&
    typeof value.challengeId === "string" &&
    "secret" in value &&
    typeof value.secret === "string" &&
    "browserSecret" in value &&
    typeof value.browserSecret === "string" &&
    "expiresAt" in value &&
    typeof value.expiresAt === "number"
  );
}

export async function POST(request: NextRequest) {
  const browser = request.headers.get("user-agent") ?? "Navegador web";
  const deviceName = `${new URL(request.url).host} · ${browser}`;
  const existingGeneration = request.cookies.get("jchat_qr_browser_generation")?.value;
  let browserGeneration =
    existingGeneration && /^[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(existingGeneration)
      ? existingGeneration
      : undefined;
  if (!browserGeneration) {
    browserGeneration = randomUUID();
  }
  const backendResponse = await proxyAuthRequest("qr/start", {}, {
    qrDeviceName: deviceName,
    qrBrowserGeneration: browserGeneration,
  });
  if (!backendResponse.ok) return backendResponse;

  let challenge: unknown;
  try {
    challenge = await backendResponse.json();
  } catch {
    return Response.json(
      { success: false, message: "El servidor devolvió un desafío QR inválido." },
      { status: 502, headers: { "Cache-Control": "no-store" } },
    );
  }
  if (!isStartedChallenge(challenge)) {
    return Response.json(
      { success: false, message: "El servidor devolvió un desafío QR incompleto." },
      { status: 502, headers: { "Cache-Control": "no-store" } },
    );
  }

  const statusResponse = await proxyAuthRequest(
    "qr/status",
    { challengeId: challenge.challengeId },
    { qrPollSecret: challenge.browserSecret },
  );
  let statusResult: unknown;
  try {
    statusResult = await statusResponse.json();
  } catch {
    statusResult = null;
  }
  const isActive =
    statusResponse.ok &&
    typeof statusResult === "object" &&
    statusResult !== null &&
    "status" in statusResult &&
    statusResult.status === "PENDING";

  if (!isActive) {
    const response = Response.json(
      { success: false, message: "El código QR fue reemplazado por una solicitud más reciente." },
      { status: 409, headers: { "Cache-Control": "no-store" } },
    );
    response.headers.append(
      "Set-Cookie",
      `jchat_qr_browser_generation=${browserGeneration}; Path=/; Max-Age=86400; HttpOnly; SameSite=Strict${process.env.NODE_ENV === "production" ? "; Secure" : ""}`,
    );
    return response;
  }

  const response = Response.json(
    {
      challengeId: challenge.challengeId,
      secret: challenge.secret,
      expiresAt: challenge.expiresAt,
    },
    { headers: { "Cache-Control": "no-store" } },
  );
  response.headers.append(
    "Set-Cookie",
    `jchat_qr_poll=${challenge.browserSecret}; Path=/api/auth/qr; Max-Age=120; HttpOnly; SameSite=Strict${process.env.NODE_ENV === "production" ? "; Secure" : ""}`,
  );
  response.headers.append(
    "Set-Cookie",
    `jchat_qr_browser_generation=${browserGeneration}; Path=/; Max-Age=86400; HttpOnly; SameSite=Strict${process.env.NODE_ENV === "production" ? "; Secure" : ""}`,
  );
  return response;
}
