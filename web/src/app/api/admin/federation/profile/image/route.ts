import { proxyAdminRequest } from "../../../_backend";

export async function GET(request: Request) {
  return proxyAdminRequest(
    request,
    "/api/admin/federation/profile/image",
    "GET",
    undefined,
    15_000,
    "image/png",
  );
}

export async function POST(request: Request) {
  return proxyAdminRequest(
    request,
    "/api/admin/federation/profile/image",
    "POST",
    await request.json(),
    30_000,
  );
}
