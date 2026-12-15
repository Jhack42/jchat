import { proxyAdminRequest } from "../../../_backend";

export async function POST(request: Request) {
  return proxyAdminRequest(
    request,
    "/api/admin/federation/profile/realtime-keys",
    "POST",
  );
}
