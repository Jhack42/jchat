import { proxyIdentityRequest } from "../../../auth/_backend";

export async function GET(
  request: Request,
  { params }: { params: Promise<{ userId: string }> },
) {
  const { userId } = await params;
  if (!/^\d+$/.test(userId)) {
    return Response.json(
      { success: false, message: "Identificador de usuario inválido." },
      { status: 400, headers: { "Cache-Control": "no-store" } },
    );
  }

  return proxyIdentityRequest(
    request,
    `/api/identities/realtime-route/${encodeURIComponent(userId)}`,
    {},
    false,
    "GET",
  );
}
