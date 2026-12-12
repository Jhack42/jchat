import { getFrontendOrigin, proxyGoogleRequest } from "../../_backend";

export async function GET(request: Request) {
  return proxyGoogleRequest(request, "redirect", getFrontendOrigin(request));
}
