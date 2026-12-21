import { proxyAuthGetRequest, proxyAuthRequest } from "../_backend";

export async function GET(request: Request) {
  const token = new URL(request.url).searchParams.get("token");
  if (!token?.trim()) {
    return Response.json(
      { success: false, message: "Falta el token de verificación." },
      { status: 400, headers: { "Cache-Control": "no-store" } },
    );
  }

  return proxyAuthGetRequest(
    "verify-email",
    new URLSearchParams({ token }),
  );
}

export async function POST(request: Request) {
  let payload: unknown;
  try {
    payload = await request.json();
  } catch (error) {
    if (error instanceof SyntaxError) {
      return Response.json(
        { success: false, message: "La solicitud no contiene JSON válido." },
        { status: 400, headers: { "Cache-Control": "no-store" } },
      );
    }
    throw error;
  }

  if (
    typeof payload !== "object" ||
    payload === null ||
    !("token" in payload) ||
    typeof payload.token !== "string" ||
    !payload.token.trim()
  ) {
    return Response.json(
      { success: false, message: "Falta el token de verificación." },
      { status: 400, headers: { "Cache-Control": "no-store" } },
    );
  }

  return proxyAuthRequest("verify-email", { token: payload.token });
}
