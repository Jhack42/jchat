import { getFrontendOrigin, proxyAuthRequest } from "../_backend";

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
    !("email" in payload) ||
    typeof payload.email !== "string" ||
    !payload.email.trim()
  ) {
    return Response.json(
      { success: false, message: "Escribe un correo electrónico válido." },
      { status: 400, headers: { "Cache-Control": "no-store" } },
    );
  }

  return proxyAuthRequest(
    "resend-verification",
    { email: payload.email.trim() },
    { frontendOrigin: getFrontendOrigin(request), timeoutMs: 130_000 },
  );
}
