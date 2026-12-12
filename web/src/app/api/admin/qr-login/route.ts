import { proxyAdminRequest } from "../_backend";

export async function GET(request: Request) {
  return proxyAdminRequest(request, "/api/admin/qr-login", "GET");
}

export async function PUT(request: Request) {
  let payload: unknown;
  try {
    payload = await request.json();
  } catch (error) {
    if (error instanceof SyntaxError) {
      return Response.json(
        { success: false, message: "El cuerpo de la solicitud no es JSON válido." },
        { status: 400, headers: { "Cache-Control": "no-store" } },
      );
    }
    throw error;
  }

  return proxyAdminRequest(request, "/api/admin/qr-login", "PUT", payload);
}
