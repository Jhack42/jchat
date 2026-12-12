import { proxyAuthGetRequest } from "../_backend";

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
