import { proxyFederationRequest } from "../_backend";

export function GET(request: Request) {
  return proxyFederationRequest(request, "/api/federation/v1/profile-image", "GET");
}
