import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

vi.mock("server-only", () => ({}));

import { proxyIdentityRequest } from "../../app/api/auth/_backend";

const fetchMock = vi.fn<typeof fetch>();
const previousNginxApiUrl = process.env.NGINX_API_URL;

describe("identity API proxy", () => {
  beforeEach(() => {
    process.env.NGINX_API_URL = "http://127.0.0.1:8080";
    fetchMock.mockResolvedValue(
      new Response(JSON.stringify({ success: true }), { status: 200 }),
    );
    vi.stubGlobal("fetch", fetchMock);
  });

  afterEach(() => {
    if (previousNginxApiUrl === undefined) {
      delete process.env.NGINX_API_URL;
    } else {
      process.env.NGINX_API_URL = previousNginxApiUrl;
    }
    vi.unstubAllGlobals();
    vi.clearAllMocks();
  });

  it("forwards mobile bearer authorization and web cookies to the backend", async () => {
    const request = new Request(
      "https://jchat.example.com/api/identities/current",
      {
        headers: {
          Authorization: "Bearer mobile-session-token",
          Cookie: "LUNA_SESSION=web-session-token",
        },
      },
    );

    await proxyIdentityRequest(
      request,
      "/api/identities/current",
      {},
      false,
      "GET",
    );

    const requestOptions = fetchMock.mock.calls[0][1];
    const forwardedHeaders = new Headers(requestOptions?.headers);
    expect(forwardedHeaders.get("authorization")).toBe(
      "Bearer mobile-session-token",
    );
    expect(forwardedHeaders.get("cookie")).toBe("LUNA_SESSION=web-session-token");
  });
});
