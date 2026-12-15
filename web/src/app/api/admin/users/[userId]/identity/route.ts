import { proxyAdminRequest } from "../../../_backend";

export async function DELETE(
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

  return proxyAdminRequest(request, `/api/admin/users/${userId}/identity`, "DELETE");
}
