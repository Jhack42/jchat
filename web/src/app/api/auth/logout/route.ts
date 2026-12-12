import { proxyAuthRequest } from "../_backend";

export async function POST(request: Request) {
  return proxyAuthRequest(
    "logout",
    {},
    {
      forwardCookies: true,
      cookieHeader: request.headers.get("cookie") ?? undefined,
    },
  );
}
