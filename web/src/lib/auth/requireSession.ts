import { cookies } from "next/headers";
import { redirect } from "next/navigation";
import type { AuthenticatedUser } from "../../types/auth";

type AuthCheckResponse = {
  authenticated: true;
  user: AuthenticatedUser;
};

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null;
}

function isAuthenticatedResponse(value: unknown): value is AuthCheckResponse {
  if (!isRecord(value) || value.authenticated !== true || !isRecord(value.user)) {
    return false;
  }

  return (
    typeof value.user.nombreUsuario === "string" &&
    typeof value.user.correo === "string" &&
    (typeof value.user.nombre === "string" || value.user.nombre === null) &&
    (typeof value.user.apellido === "string" || value.user.apellido === null) &&
    Array.isArray(value.user.roles) &&
    value.user.roles.every((role) => typeof role === "string") &&
    (typeof value.user.picture === "string" ||
      value.user.picture === null ||
      !("picture" in value.user))
  );
}

export async function requireSession(): Promise<AuthenticatedUser> {
  const cookieStore = await cookies();
  const session =
    cookieStore.get("LUNA_SESSION") ?? cookieStore.get("auth_token");
  if (!session?.value) {
    redirect("/login");
  }

  const backendBaseUrl = process.env.BACKEND_API_URL;
  if (!backendBaseUrl) {
    redirect("/login");
  }

  let checkUrl: URL;
  try {
    checkUrl = new URL("/api/auth/check", backendBaseUrl);
  } catch {
    redirect("/login");
  }

  if (
    !["http:", "https:"].includes(checkUrl.protocol) ||
    checkUrl.username ||
    checkUrl.password
  ) {
    redirect("/login");
  }

  let response: Response;
  try {
    response = await fetch(checkUrl, {
      method: "GET",
      headers: {
        Accept: "application/json",
        Cookie: `${session.name}=${session.value}`,
      },
      cache: "no-store",
      signal: AbortSignal.timeout(5_000),
    });
  } catch (error) {
    if (
      error instanceof TypeError ||
      (error instanceof Error && error.name === "TimeoutError")
    ) {
      redirect("/login");
    }

    throw error;
  }

  if (!response.ok) {
    redirect("/login");
  }

  let body: unknown;
  try {
    body = await response.json();
  } catch (error) {
    if (error instanceof SyntaxError) {
      redirect("/login");
    }

    throw error;
  }

  if (!isAuthenticatedResponse(body)) {
    redirect("/login");
  }

  return body.user;
}

export async function requireAdminSession(): Promise<AuthenticatedUser> {
  const user = await requireSession();
  if (!user.roles.includes("ROLE_ADMIN")) {
    redirect("/");
  }

  return user;
}
