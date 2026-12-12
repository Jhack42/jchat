import { proxyAuthGetRequest } from "../_backend";

export async function GET(request: Request) {
  return proxyAuthGetRequest(
    "check",
    new URLSearchParams(),
    request.headers.get("cookie") ?? "",
  );
}
