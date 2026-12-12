import { proxyAdminRequest } from "../../../_backend";

export async function POST(request: Request) {
  return proxyAdminRequest(
    request,
    "/api/admin/federation/alliances/propose",
    "POST",
    await request.json(),
    40_000,
  );
}
