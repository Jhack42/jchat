import { proxyFederationRequest } from "../../_backend";

export function POST(request: Request) {
  return proxyFederationRequest(request, "/api/federation/v1/alliances/proposals", "POST");
}
