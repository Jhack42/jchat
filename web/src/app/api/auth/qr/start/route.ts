import { proxyAuthRequest } from "../../_backend";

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

export async function POST(request: Request) {
  const browser = request.headers.get("user-agent") ?? "Navegador web";
  const deviceName = `${new URL(request.url).host} · ${browser}`;
  const backendResponse = await proxyAuthRequest("qr/start", {}, {
    qrDeviceName: deviceName,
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
  return response;
}
