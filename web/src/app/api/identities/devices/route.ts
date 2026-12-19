import { proxyIdentityRequest } from "../../auth/_backend";

export async function GET(request: Request) {
  return proxyIdentityRequest(request, "/api/identities/devices", {}, false, "GET");
}
