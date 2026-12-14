import "server-only";

type NginxBackendUrlResult =
  | { ok: true; url: URL }
  | { ok: false; reason: "missing" | "invalid" };

export function resolveNginxBackendUrl(path: string): NginxBackendUrlResult {
  const nginxApiUrl = process.env.NGINX_API_URL;
  if (!nginxApiUrl) {
    return { ok: false, reason: "missing" };
  }

  let baseUrl: URL;
  try {
    baseUrl = new URL(nginxApiUrl);
  } catch (error) {
    if (error instanceof TypeError) {
      return { ok: false, reason: "invalid" };
    }
    throw error;
  }

  if (
    !["http:", "https:"].includes(baseUrl.protocol) ||
    baseUrl.username ||
    baseUrl.password ||
    baseUrl.pathname !== "/" ||
    baseUrl.search ||
    baseUrl.hash ||
    !path.startsWith("/api/") ||
    path.includes("\\") ||
    path.includes("?") ||
    path.includes("#") ||
    path.split("/").includes("..")
  ) {
    return { ok: false, reason: "invalid" };
  }

  return {
    ok: true,
    url: new URL(`/bak${path}`, baseUrl.origin),
  };
}
