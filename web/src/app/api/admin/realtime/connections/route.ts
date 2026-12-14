import { proxyAdminRequest } from "../../_backend";

export async function GET(request: Request) {
  return proxyAdminRequest(request, "/api/admin/realtime/connections", "GET");
}
