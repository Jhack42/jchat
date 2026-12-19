"use client";

import Image from "next/image";
import { useRouter } from "next/navigation";
import { Link, useTransitionRouter } from "next-view-transitions";
import {
  ArrowRight,
  Eye,
  EyeOff,
  LoaderCircle,
  LockKeyhole,
  Mail,
  QrCode,
  Server,
  Users,
} from "lucide-react";
import { sileo } from "sileo";
import { useEffect, useState, type FormEvent } from "react";
import { ServerStatusIndicator } from "./ServerStatusIndicator";
import { QrLoginPanel } from "../../components/auth/QrLoginPanel";
import { GoogleLoginButton } from "../../components/auth/GoogleLoginButton";
import { ThemeToggle } from "../../components/theme/ThemeToggle";

type LoginResponse = {
  success: boolean;
  message: string;
};

type SetupStatus = {
  registrationOpen: boolean;
  qrLoginEnabled: boolean;
  googleLoginEnabled?: boolean;
};

type PublicServerProfile = {
  title?: string;
  description?: string;
  imagePublished: boolean;
  userCount?: number;
};

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null;
}

function getPublicServerProfile(value: unknown): PublicServerProfile | null {
  if (!isRecord(value) || !isRecord(value.profile)) return null;
  const profile = value.profile;

  const title =
    typeof profile.title === "string" ? profile.title.trim() : "";
  const description =
    typeof profile.description === "string" ? profile.description.trim() : "";
  const imagePublished =
    typeof profile.imageUrl === "string" && profile.imageUrl.length > 0;
  const userCount =
    typeof profile.userCount === "number" &&
    Number.isSafeInteger(profile.userCount) &&
    profile.userCount >= 0
      ? profile.userCount
      : undefined;

  if (!title && !description && !imagePublished && userCount === undefined) {
    return null;
  }

  return {
    title: title || undefined,
    description: description || undefined,
    imagePublished,
    userCount,
  };
}

function PublicServerProfileCard({
  profile,
}: {
  profile: PublicServerProfile;
}) {
  return (
    <section
      aria-label="Perfil del servidor"
      className="relative mb-7 overflow-hidden rounded-3xl border border-slate-200 bg-white p-5 text-left shadow-xl shadow-slate-950/10 dark:border-[#26343b] dark:bg-[#111b21] lg:border-white/15 lg:bg-white/[0.07] lg:shadow-black/10"
    >
      <div className="pointer-events-none absolute -right-10 -top-12 size-36 rounded-full bg-indigo-400/10 blur-2xl lg:bg-indigo-400/20" />
      <div className="relative flex items-center gap-4">
        <div className="shrink-0 rounded-[18px] bg-gradient-to-br from-sky-400 via-indigo-500 to-violet-500 p-0.5 shadow-lg shadow-indigo-950/20">
          {profile.imagePublished ? (
            <Image
              alt=""
              className="size-14 rounded-2xl object-cover"
              height={56}
              src="/api/public/server-profile/image"
              unoptimized
              width={56}
            />
          ) : (
            <div className="flex size-14 items-center justify-center rounded-2xl bg-slate-50 text-indigo-600 dark:bg-[#202c33] dark:text-[#9d9cff] lg:bg-[#17212b] lg:text-indigo-200">
              <Server aria-hidden="true" className="size-7" />
            </div>
          )}
        </div>
        <div className="min-w-0">
          <h2 className="truncate text-lg font-semibold tracking-tight text-slate-950 dark:text-[#e9edef] lg:text-white">
            {profile.title ?? "JChat"}
          </h2>
          {profile.description && (
            <p className="mt-1 line-clamp-2 text-sm leading-5 text-slate-600 dark:text-[#aebac1] lg:text-slate-300">
              {profile.description}
            </p>
          )}
        </div>
      </div>
      {profile.userCount !== undefined && (
        <div className="relative mt-4 flex items-center gap-2 border-t border-slate-200 pt-3 text-sm text-slate-600 dark:border-[#26343b] dark:text-[#aebac1] lg:border-white/10 lg:text-slate-300">
          <Users aria-hidden="true" className="size-4 text-indigo-600 dark:text-[#9d9cff] lg:text-indigo-200" />
          <span>
            <strong className="font-semibold text-slate-900 dark:text-[#e9edef] lg:text-white">
              {new Intl.NumberFormat().format(profile.userCount)}
            </strong>{" "}
            {profile.userCount === 1 ? "usuario registrado" : "usuarios registrados"}
          </span>
        </div>
      )}
    </section>
  );
}

function isSetupStatus(value: unknown): value is SetupStatus {
  return (
    typeof value === "object" &&
    value !== null &&
    "registrationOpen" in value &&
    typeof value.registrationOpen === "boolean" &&
    "qrLoginEnabled" in value &&
    typeof value.qrLoginEnabled === "boolean" &&
    (!("googleLoginEnabled" in value) ||
      typeof value.googleLoginEnabled === "boolean")
  );
}

function isAuthenticatedResponse(value: unknown): boolean {
  return (
    typeof value === "object" &&
    value !== null &&
    "authenticated" in value &&
    value.authenticated === true &&
    "user" in value &&
    typeof value.user === "object" &&
    value.user !== null
  );
}

function isLoginResponse(value: unknown): value is LoginResponse {
  return (
    typeof value === "object" &&
    value !== null &&
    "success" in value &&
    typeof value.success === "boolean" &&
    "message" in value &&
    typeof value.message === "string"
  );
}

function BrandMark({
  compact = false,
  inverted = false,
}: {
  compact?: boolean;
  inverted?: boolean;
}) {
  return (
    <div
      className={`flex items-center gap-3 ${compact ? "justify-center lg:justify-start" : ""}`}
    >
      <Image
        alt="JChat"
        className="size-11 rounded-2xl shadow-lg shadow-indigo-950/25"
        height={44}
        src="/img/logo.png"
        width={44}
      />
      <span
        className={`text-xl font-bold tracking-tight ${inverted ? "text-white" : "text-slate-950 dark:text-[#e9edef]"}`}
      >
        jchat<span className="text-indigo-500">.</span>
      </span>
    </div>
  );
}

export default function LoginPage() {
  const router = useRouter();
  const transitionRouter = useTransitionRouter();
  const [loginMode, setLoginMode] = useState<"qr" | "password">("password");
  const [setupStatus, setSetupStatus] = useState<SetupStatus | null>(null);
  const [setupError, setSetupError] = useState("");
  const [publicServerProfile, setPublicServerProfile] =
    useState<PublicServerProfile | null>(null);
  const [email, setEmail] = useState("");
  const [password, setPassword] = useState("");
  const [showPassword, setShowPassword] = useState(false);
  const [isSubmitting, setIsSubmitting] = useState(false);

  useEffect(() => {
    const url = new URL(window.location.href);
    if (url.searchParams.get("reason") === "session_revoked") {
      sileo.error({
        title: "Sesión cerrada",
        description: "Esta sesión fue cerrada desde otro dispositivo.",
      });
      router.replace("/login");
      return;
    }
    if (url.searchParams.get("oauth") === "success") {
      sileo.success({ title: "Sesión iniciada con Google" });
      transitionRouter.replace("/");
      return;
    }

    const error = url.searchParams.get("error");
    if (error) {
      sileo.error({ title: "No se pudo iniciar sesión con Google", description: error });
      router.replace("/login");
    }
  }, [router, transitionRouter]);

  useEffect(() => {
    let active = true;

    async function loadPublicServerProfile() {
      try {
        const response = await fetch("/api/public/server-profile", {
          cache: "no-store",
          signal: AbortSignal.timeout(5_000),
        });
        if (!response.ok) return;

        const result: unknown = await response.json();
        if (active) {
          setPublicServerProfile(getPublicServerProfile(result));
        }
      } catch (error) {
        if (active) setPublicServerProfile(null);
        if (
          !(error instanceof TypeError) &&
          !(error instanceof SyntaxError) &&
          !(error instanceof Error && error.name === "TimeoutError")
        ) {
          throw error;
        }
      }
    }

    void loadPublicServerProfile();
    return () => {
      active = false;
    };
  }, []);

  useEffect(() => {
    let active = true;

    async function loadSetupStatus() {
      try {
        const sessionResponse = await fetch("/api/auth/check", {
          cache: "no-store",
          signal: AbortSignal.timeout(5_000),
        });
        if (sessionResponse.ok) {
          const session: unknown = await sessionResponse.json();
          if (!active) return;
          if (isAuthenticatedResponse(session)) {
            transitionRouter.replace("/");
            return;
          }
        }
      } catch {
        if (!active) return;
        // Continue so the setup request can report whether the backend is available.
      }

      try {
        const response = await fetch("/api/auth/setup/status", {
          cache: "no-store",
          signal: AbortSignal.timeout(7_000),
        });
        const result: unknown = await response.json();
        if (!response.ok || !isSetupStatus(result)) {
          const message =
            typeof result === "object" &&
            result !== null &&
            "message" in result &&
            typeof result.message === "string"
              ? result.message
              : "No se pudo consultar el estado inicial del servidor.";
          throw new Error(message);
        }

        if (!active) return;
        if (result.registrationOpen) {
          transitionRouter.replace("/register");
          return;
        }
        setLoginMode(result.qrLoginEnabled ? "qr" : "password");
        setSetupStatus(result);
      } catch (error) {
        if (active) {
          setSetupError(
            error instanceof Error
              ? error.message
              : "No se pudo consultar el estado inicial del servidor.",
          );
        }
      }
    }

    void loadSetupStatus();
    return () => {
      active = false;
    };
  }, [router, transitionRouter]);

  async function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setIsSubmitting(true);

    try {
      const response = await fetch("/api/auth/login", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ email, password }),
        signal: AbortSignal.timeout(15_000),
      });

      const responseText = await response.text();
      let result: unknown;
      try {
        result = JSON.parse(responseText);
      } catch (error) {
        if (error instanceof SyntaxError) {
          result = responseText;
        } else {
          throw error;
        }
      }

      if (!isLoginResponse(result)) {
        sileo.error({
          title: "Error",
          description:
            typeof result === "string"
              ? result
              : JSON.stringify(result) ||
                response.statusText ||
                String(response.status),
        });
        return;
      }

      if (!response.ok || !result.success) {
        sileo.error({
          title: result.message,
        });
        return;
      }

      sileo.success({
        title: result.message,
      });
      setPassword("");
      transitionRouter.replace("/");
    } catch (error) {
      sileo.error({
        title: error instanceof Error ? error.message : String(error),
      });
    } finally {
      setIsSubmitting(false);
    }
  }

  return (
    <main className="relative flex min-h-screen items-center justify-center overflow-hidden bg-[#eef1f7] p-4 transition-colors sm:p-6 lg:p-8 dark:bg-[#0b141a]">
      <div className="pointer-events-none absolute inset-0 bg-[radial-gradient(circle_at_15%_20%,rgba(99,102,241,0.12),transparent_28%),radial-gradient(circle_at_85%_80%,rgba(14,165,233,0.10),transparent_24%)] dark:opacity-60" />
      <div className="relative grid min-h-[min(720px,calc(100vh-3rem))] w-full max-w-6xl overflow-hidden rounded-[28px] border border-white/80 bg-white shadow-[0_30px_90px_-42px_rgba(15,23,42,0.45)] lg:grid-cols-[1.02fr_0.98fr] dark:border-[#26343b] dark:bg-[#111b21] dark:shadow-[0_30px_90px_-42px_rgba(0,0,0,0.8)]">
        <aside className="relative hidden overflow-hidden bg-[#11162b] px-12 py-12 text-white lg:flex lg:flex-col lg:justify-between xl:px-16 dark:bg-[#0d171c]">
          <div className="pointer-events-none absolute -right-36 -top-32 size-[26rem] rounded-full border border-white/[0.07]" />
          <div className="pointer-events-none absolute -right-16 -top-12 size-[22rem] rounded-full border border-white/[0.07]" />
          <div className="pointer-events-none absolute -bottom-48 -left-36 size-[32rem] rounded-full bg-indigo-500/10 blur-3xl" />

          <div className="relative z-10">
            <BrandMark compact inverted />
          </div>

          <div className="relative z-10 my-10">
            <div className="mb-7 inline-flex items-center gap-2 rounded-full border border-white/10 bg-white/[0.06] px-3.5 py-2 text-xs font-medium text-indigo-100">
              <span className="size-2 rounded-full bg-emerald-400 shadow-[0_0_12px_rgba(52,211,153,0.8)]" />
              Un espacio para estar cerca
            </div>
            <h1 className="max-w-md text-4xl font-semibold leading-[1.12] tracking-tight xl:text-5xl">
              Tus conversaciones,
              <br />
              <span className="text-indigo-300">a tu manera.</span>
            </h1>
            <p className="mt-5 max-w-sm text-base leading-7 text-slate-300">
              Conecta con las personas que importan, desde cualquier lugar y en
              tus propios términos.
            </p>

            {publicServerProfile ? (
              <PublicServerProfileCard profile={publicServerProfile} />
            ) : (
              <div className="mt-12 max-w-sm rounded-2xl border border-white/10 bg-white/[0.07] p-5 shadow-2xl shadow-black/10 backdrop-blur">
                <div className="flex items-center gap-3">
                  <div className="flex size-10 items-center justify-center rounded-full bg-gradient-to-br from-violet-300 to-indigo-500 text-sm font-bold text-white">
                    M
                  </div>
                  <div>
                    <p className="text-sm font-semibold text-white">María</p>
                    <p className="text-xs text-slate-400">en línea ahora</p>
                  </div>
                  <span className="ml-auto size-2 rounded-full bg-emerald-400" />
                </div>
                <div className="mt-5 space-y-3">
                  <div className="w-fit rounded-2xl rounded-tl-md bg-white/10 px-4 py-2.5 text-sm text-slate-200">
                    ¿Nos vemos pronto? ✨
                  </div>
                  <div className="ml-auto w-fit rounded-2xl rounded-tr-md bg-indigo-500 px-4 py-2.5 text-sm text-white">
                    ¡Claro que sí! 💜
                  </div>
                </div>
                <div className="mt-5 flex items-center gap-2 border-t border-white/10 pt-4">
                  <span className="size-1.5 rounded-full bg-indigo-300" />
                  <span className="size-1.5 rounded-full bg-indigo-300/70" />
                  <span className="size-1.5 rounded-full bg-indigo-300/40" />
                  <span className="ml-1 text-xs text-slate-400">
                    Mensajes privados, siempre.
                  </span>
                </div>
              </div>
            )}
          </div>

          <p className="relative z-10 text-xs text-slate-500">
            JChat · Conversaciones que se sienten cerca.
          </p>
        </aside>

        <section className="relative flex items-center justify-center px-6 py-10 sm:px-12 lg:px-14 xl:px-16">
          <div className="absolute right-16 top-5 sm:right-16 sm:top-7">
            <ThemeToggle />
          </div>
          <div className="w-full max-w-md">
            <div className="mb-8 lg:hidden">
              <BrandMark compact />
            </div>
            {publicServerProfile && (
              <div className="lg:hidden">
                <PublicServerProfileCard profile={publicServerProfile} />
              </div>
            )}

            <div className="mb-7">
              <p className="mb-3 text-xs font-bold uppercase tracking-[0.18em] text-indigo-600 dark:text-[#53c7a3]">
                Qué bueno verte
              </p>
              <h2 className="text-3xl font-semibold tracking-tight text-slate-950 sm:text-[40px] dark:text-[#e9edef]">
                {loginMode === "qr" ? "Vincula tu dispositivo" : "Inicia sesión"}
              </h2>
              {loginMode === "password" && (
                <p className="mt-3 text-[15px] leading-6 text-slate-500 dark:text-[#8696a0]">
                  Ingresa tus datos para continuar en JChat.
                </p>
              )}
            </div>

            {!setupStatus ? (
              setupError ? (
                <p
                  className="rounded-xl border border-rose-200 bg-rose-50 px-4 py-3 text-sm text-rose-700 dark:border-rose-900/60 dark:bg-rose-950/30 dark:text-rose-300"
                  role="alert"
                >
                  {setupError}
                </p>
              ) : (
                <div
                  className="flex items-center justify-center gap-3 py-12 text-sm text-slate-500 dark:text-[#8696a0]"
                  role="status"
                >
                  <LoaderCircle aria-hidden="true" className="size-5 animate-spin" />
                  Preparando el acceso…
                </div>
              )
            ) : loginMode === "qr" && setupStatus.qrLoginEnabled ? (
              <QrLoginPanel />
            ) : (
              <>
            <form className="space-y-4" onSubmit={handleSubmit}>
              <div>
                <label
                  htmlFor="email"
                  className="mb-2 block text-sm font-medium text-slate-700 dark:text-[#d1d7db]"
                >
                  Correo electrónico
                </label>
                <div className="relative">
                  <span className="pointer-events-none absolute inset-y-0 left-4 flex items-center text-slate-400">
                    <Mail aria-hidden="true" className="size-5" />
                  </span>
                  <input
                    id="email"
                    name="email"
                    type="email"
                    autoComplete="email"
                    autoCapitalize="none"
                    spellCheck={false}
                    value={email}
                    onChange={(event) => setEmail(event.target.value)}
                    placeholder="tu@correo.com"
                    className="h-13 w-full rounded-xl border border-slate-200 bg-slate-50/80 pl-12 pr-4 text-[15px] text-slate-950 outline-none transition placeholder:text-slate-400 hover:border-slate-300 focus:border-indigo-400 focus:bg-white focus:ring-4 focus:ring-indigo-100 dark:border-[#374248] dark:bg-[#202c33] dark:text-[#e9edef] dark:placeholder:text-[#8696a0] dark:hover:border-[#46545d] dark:focus:border-[#00a884] dark:focus:bg-[#202c33] dark:focus:ring-[#00a884]/10"
                  />
                </div>
              </div>

              <div>
                <div className="mb-2 flex items-center justify-between">
                  <label
                    htmlFor="password"
                    className="block text-sm font-medium text-slate-700 dark:text-[#d1d7db]"
                  >
                    Contraseña
                  </label>
                </div>
                <div className="relative">
                  <span className="pointer-events-none absolute inset-y-0 left-4 flex items-center text-slate-400">
                    <LockKeyhole aria-hidden="true" className="size-5" />
                  </span>
                  <input
                    id="password"
                    name="password"
                    type={showPassword ? "text" : "password"}
                    autoComplete="current-password"
                    value={password}
                    onChange={(event) => setPassword(event.target.value)}
                    placeholder="Ingresa tu contraseña"
                    className="h-13 w-full rounded-xl border border-slate-200 bg-slate-50/80 pl-12 pr-14 text-[15px] text-slate-950 outline-none transition placeholder:text-slate-400 hover:border-slate-300 focus:border-indigo-400 focus:bg-white focus:ring-4 focus:ring-indigo-100 dark:border-[#374248] dark:bg-[#202c33] dark:text-[#e9edef] dark:placeholder:text-[#8696a0] dark:hover:border-[#46545d] dark:focus:border-[#00a884] dark:focus:bg-[#202c33] dark:focus:ring-[#00a884]/10"
                  />
                  <button
                    type="button"
                    onClick={() => setShowPassword((visible) => !visible)}
                    aria-label={showPassword ? "Ocultar contraseña" : "Mostrar contraseña"}
                    aria-pressed={showPassword}
                    className="absolute inset-y-0 right-0 flex items-center px-4 text-slate-400 transition hover:text-slate-700 focus-visible:outline-2 focus-visible:outline-offset-[-5px] focus-visible:outline-indigo-500 dark:text-[#8696a0] dark:hover:text-[#e9edef]"
                  >
                    {showPassword ? (
                      <EyeOff aria-hidden="true" className="size-5" />
                    ) : (
                      <Eye aria-hidden="true" className="size-5" />
                    )}
                  </button>
                </div>
              </div>

              <button
                type="submit"
                disabled={isSubmitting}
                className="mt-1 flex h-13 w-full items-center justify-center gap-2 rounded-xl bg-indigo-600 px-5 text-[15px] font-semibold text-white shadow-lg shadow-indigo-600/20 transition hover:bg-indigo-700 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-600 disabled:cursor-not-allowed disabled:opacity-70 dark:bg-[#00a884] dark:text-[#062e25] dark:shadow-[#00a884]/10 dark:hover:bg-[#06cf9c] dark:focus-visible:outline-[#00a884]"
              >
                {isSubmitting ? (
                  <>
                    <span className="size-4 animate-spin rounded-full border-2 border-white/40 border-t-white" />
                    Verificando…
                  </>
                ) : (
                  <>
                    Entrar a mi cuenta
                    <ArrowRight aria-hidden="true" className="size-5" />
                  </>
                )}
              </button>
            </form>

            {setupStatus.googleLoginEnabled !== false && (
              <>
                <div className="my-6 flex items-center gap-4">
                  <span className="h-px flex-1 bg-slate-200 dark:bg-[#26343b]" />
                  <span className="text-[11px] font-medium uppercase tracking-wider text-slate-400 dark:text-[#8696a0]">
                    O continúa con
                  </span>
                  <span className="h-px flex-1 bg-slate-200 dark:bg-[#26343b]" />
                </div>

                <GoogleLoginButton />

                <p className="text-center text-xs leading-5 text-slate-400 dark:text-[#8696a0]">
                  Acceso seguro con tu cuenta de Google o tus credenciales de JChat.
                </p>
              </>
            )}
            <p className="mt-5 text-center text-sm text-slate-500 dark:text-[#8696a0]">
              ¿Aún no tienes cuenta?{" "}
              <Link
                href="/register"
                className="font-semibold text-indigo-600 transition hover:text-indigo-700 dark:text-[#53c7a3] dark:hover:text-[#06cf9c]"
              >
                Crear cuenta
              </Link>
            </p>
              </>
            )}

            {setupStatus?.qrLoginEnabled && (
              <button
                className="mt-5 flex h-12 w-full items-center justify-center gap-2 rounded-xl border border-slate-200 bg-white px-4 text-sm font-semibold text-slate-700 transition hover:border-indigo-200 hover:bg-indigo-50/50 hover:text-indigo-700 dark:border-[#374248] dark:bg-[#202c33] dark:text-[#d1d7db] dark:hover:border-[#46545d] dark:hover:bg-[#2a3942] dark:hover:text-[#53c7a3]"
                onClick={() =>
                  setLoginMode((mode) => (mode === "qr" ? "password" : "qr"))
                }
                type="button"
              >
                {loginMode === "qr" ? (
                  <>
                    <Mail aria-hidden="true" className="size-4" />
                    Usar correo y contraseña
                  </>
                ) : (
                  <>
                    <QrCode aria-hidden="true" className="size-4" />
                    Iniciar con código QR
                  </>
                )}
              </button>
            )}
            {loginMode === "qr" && (
              <p className="mt-5 text-center text-sm text-slate-500 dark:text-[#8696a0]">
                ¿Aún no tienes cuenta?{" "}
                <Link
                  href="/register"
                  className="font-semibold text-indigo-600 transition hover:text-indigo-700 dark:text-[#53c7a3] dark:hover:text-[#06cf9c]"
                >
                  Crear cuenta
                </Link>
              </p>
            )}
          </div>
        </section>
      </div>
      <ServerStatusIndicator />
    </main>
  );
}
