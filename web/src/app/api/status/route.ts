import { resolveNginxBackendUrl } from "../../../lib/nginxBackendUrl";

function isHealthResponse(value: unknown): value is { authenticated: boolean } {
  return (
    typeof value === "object" &&
    value !== null &&
    "authenticated" in value &&
    typeof value.authenticated === "boolean"
  );
}

export async function GET() {
  const resolvedHealthUrl = resolveNginxBackendUrl("/api/auth/check");
  if (!resolvedHealthUrl.ok) {
    return Response.json(
      { connected: false },
      { headers: { "Cache-Control": "no-store" } },
    );
  }
  const healthUrl = resolvedHealthUrl.url;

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
