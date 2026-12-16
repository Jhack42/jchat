import { proxyPublicServerProfileRequest } from "../_backend";

export function GET(request: Request) {
  return proxyPublicServerProfileRequest(
    request,
    "/api/public/server-profile/image",
  );
}
