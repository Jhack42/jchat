import { proxyAuthRequest } from "../_backend";

export async function POST(request: Request) {
  let payload: unknown;

  try {
    payload = await request.json();
  } catch (error) {
    if (error instanceof SyntaxError) {
      payload = null;
    } else {
      throw error;
    }
  }

  return proxyAuthRequest(
    "login",
    payload,
    { forwardCookies: true },
  );
}
