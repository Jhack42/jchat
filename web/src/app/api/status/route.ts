function isHealthResponse(value: unknown): value is { authenticated: boolean } {
  return (
    typeof value === "object" &&
    value !== null &&
    "authenticated" in value &&
    typeof value.authenticated === "boolean"
  );
}

export async function GET() {
  const backendBaseUrl = process.env.BACKEND_API_URL;
  if (!backendBaseUrl) {
    return Response.json(
      { connected: false },
      { headers: { "Cache-Control": "no-store" } },
    );
  }

  let healthUrl: URL;
  try {
    healthUrl = new URL("/api/auth/check", backendBaseUrl);
  } catch {
    return Response.json(
      { connected: false },
      { headers: { "Cache-Control": "no-store" } },
    );
  }

  if (
    !["http:", "https:"].includes(healthUrl.protocol) ||
    healthUrl.username ||
    healthUrl.password
  ) {
    return Response.json(
      { connected: false },
      { headers: { "Cache-Control": "no-store" } },
    );
  }

  try {
    const response = await fetch(healthUrl, {
      headers: { Accept: "application/json" },
      cache: "no-store",
      signal: AbortSignal.timeout(3000),
    });

    if (!response.ok) {
      return Response.json(
        { connected: false },
        { headers: { "Cache-Control": "no-store" } },
      );
    }

    let body: unknown;
    try {
      body = await response.json();
    } catch (error) {
      if (error instanceof SyntaxError) {
        return Response.json(
          { connected: false },
          { headers: { "Cache-Control": "no-store" } },
        );
      }

      throw error;
    }

    return Response.json(
      { connected: isHealthResponse(body) },
      { headers: { "Cache-Control": "no-store" } },
    );
  } catch (error) {
    if (
      error instanceof TypeError ||
      (error instanceof Error && error.name === "TimeoutError")
    ) {
      return Response.json(
        { connected: false },
        { headers: { "Cache-Control": "no-store" } },
      );
    }

    throw error;
  }
}
