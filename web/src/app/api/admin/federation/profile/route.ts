import { proxyAdminRequest } from "../../_backend";

export async function GET(request: Request) {
  return proxyAdminRequest(request, "/api/admin/federation/profile", "GET");
}

export async function PUT(request: Request) {
  return proxyAdminRequest(
    request,
    "/api/admin/federation/profile",
    "PUT",
    await request.json(),
  );
}
