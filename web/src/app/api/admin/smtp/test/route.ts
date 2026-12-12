import { proxyAdminRequest } from "../../_backend";

export async function POST(request: Request) {
  return proxyAdminRequest(request, "/api/admin/smtp/test", "POST", {}, 130_000);
}
