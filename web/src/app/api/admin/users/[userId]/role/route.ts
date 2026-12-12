import { proxyAdminRequest } from "../../../_backend";

export async function PATCH(
  request: Request,
  context: { params: Promise<{ userId: string }> },
) {
  const { userId } = await context.params;
  if (!/^[1-9]\d*$/.test(userId)) {
    return Response.json(
      { success: false, message: "Identificador de usuario inválido." },
      { status: 400, headers: { "Cache-Control": "no-store" } },
    );
  }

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
    !("role" in payload) ||
    (payload.role !== "ROLE_ADMIN" && payload.role !== "ROLE_USER")
  ) {
    return Response.json(
      { success: false, message: "El rol debe ser ROLE_ADMIN o ROLE_USER." },
      { status: 400, headers: { "Cache-Control": "no-store" } },
    );
  }

  return proxyAdminRequest(request, `/api/admin/users/${userId}/role`, "PATCH", payload);
}
