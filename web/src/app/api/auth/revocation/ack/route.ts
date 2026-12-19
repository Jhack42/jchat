import { proxyAuthRequest } from "../../_backend";

export async function POST(request: Request) {
  return proxyAuthRequest(
    "revocation/ack",
    {},
    {
      forwardCookies: true,
      cookieHeader: request.headers.get("cookie") ?? undefined,
    },
  );
}
