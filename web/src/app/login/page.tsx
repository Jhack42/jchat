"use client";

import Link from "next/link";
import { useRouter } from "next/navigation";
import {
  ArrowRight,
  Eye,
  EyeOff,
  LoaderCircle,
  LockKeyhole,
  Mail,
  MessageCircle,
  QrCode,
} from "lucide-react";
import { sileo } from "sileo";
import { useEffect, useState, type FormEvent } from "react";
import { ServerStatusIndicator } from "./ServerStatusIndicator";
import { QrLoginPanel } from "../../components/auth/QrLoginPanel";
import { GoogleLoginButton } from "../../components/auth/GoogleLoginButton";

type LoginResponse = {
  success: boolean;
  message: string;
};

type SetupStatus = {
  registrationOpen: boolean;
  qrLoginEnabled: boolean;
  googleLoginEnabled?: boolean;
};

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
      <div className="flex size-11 items-center justify-center rounded-2xl bg-indigo-500 text-white shadow-lg shadow-indigo-950/25">
        <MessageCircle aria-hidden="true" className="size-6" />
      </div>
      <span
        className={`text-xl font-bold tracking-tight ${inverted ? "text-white" : "text-slate-950"}`}
      >
        jchat<span className="text-indigo-500">.</span>
      </span>
    </div>
  );
}

export default function LoginPage() {
  const router = useRouter();
  const [loginMode, setLoginMode] = useState<"qr" | "password">("password");
  const [setupStatus, setSetupStatus] = useState<SetupStatus | null>(null);
  const [setupError, setSetupError] = useState("");
  const [email, setEmail] = useState("");
  const [password, setPassword] = useState("");
  const [showPassword, setShowPassword] = useState(false);
  const [isSubmitting, setIsSubmitting] = useState(false);

  useEffect(() => {
    const url = new URL(window.location.href);
    if (url.searchParams.get("oauth") === "success") {
      sileo.success({ title: "Sesión iniciada con Google" });
      router.replace("/");
      return;
    }

    const error = url.searchParams.get("error");
    if (error) {
      sileo.error({ title: "No se pudo iniciar sesión con Google", description: error });
      router.replace("/login");
    }
  }, [router]);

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
            router.replace("/");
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
          router.replace("/register");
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
  }, [router]);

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
      router.replace("/");
    } catch (error) {
      sileo.error({
        title: error instanceof Error ? error.message : String(error),
      });
    } finally {
      setIsSubmitting(false);
    }
  }

  return (
    <main className="flex min-h-screen items-center justify-center bg-[#f4f6fb] p-4 sm:p-8">
      <div className="grid min-h-[min(760px,calc(100vh-4rem))] w-full max-w-6xl overflow-hidden rounded-[2rem] bg-white shadow-[0_32px_100px_-48px_rgba(27,39,76,0.35)] lg:grid-cols-[1.02fr_0.98fr]">
        <aside className="relative hidden overflow-hidden bg-[#10152a] px-12 py-12 text-white lg:flex lg:flex-col lg:justify-between xl:px-16">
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
          </div>

          <p className="relative z-10 text-xs text-slate-500">
            JChat · Conversaciones que se sienten cerca.
          </p>
        </aside>

        <section className="flex items-center justify-center px-6 py-10 sm:px-12 lg:px-14 xl:px-20">
          <div className="w-full max-w-md">
            <div className="mb-10 lg:hidden">
              <BrandMark compact />
            </div>

            <div className="mb-9">
              <p className="mb-3 text-sm font-semibold uppercase tracking-[0.16em] text-indigo-600">
                Qué bueno verte
              </p>
              <h2 className="text-3xl font-semibold tracking-tight text-slate-950 sm:text-4xl">
                {loginMode === "qr" ? "Vincula tu dispositivo" : "Inicia sesión"}
              </h2>
              <p className="mt-3 text-[15px] leading-6 text-slate-500">
                {loginMode === "qr"
                  ? "Escanea el código con la app de JChat y aprueba el acceso."
                  : "Ingresa tus datos para continuar en JChat."}
              </p>
            </div>

            {!setupStatus ? (
              setupError ? (
                <p
                  className="rounded-xl border border-rose-200 bg-rose-50 px-4 py-3 text-sm text-rose-700"
                  role="alert"
                >
                  {setupError}
                </p>
              ) : (
                <div
                  className="flex items-center justify-center gap-3 py-12 text-sm text-slate-500"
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
            <form className="space-y-5" onSubmit={handleSubmit}>
              <div>
                <label
                  htmlFor="email"
                  className="mb-2 block text-sm font-medium text-slate-700"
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
                    className="h-14 w-full rounded-xl border border-slate-200 bg-slate-50/70 pl-12 pr-4 text-[15px] text-slate-950 outline-none transition placeholder:text-slate-400 hover:border-slate-300 focus:border-indigo-400 focus:bg-white focus:ring-4 focus:ring-indigo-100"
                  />
                </div>
              </div>

              <div>
                <div className="mb-2 flex items-center justify-between">
                  <label
                    htmlFor="password"
                    className="block text-sm font-medium text-slate-700"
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
                    className="h-14 w-full rounded-xl border border-slate-200 bg-slate-50/70 pl-12 pr-14 text-[15px] text-slate-950 outline-none transition placeholder:text-slate-400 hover:border-slate-300 focus:border-indigo-400 focus:bg-white focus:ring-4 focus:ring-indigo-100"
                  />
                  <button
                    type="button"
                    onClick={() => setShowPassword((visible) => !visible)}
                    aria-label={showPassword ? "Ocultar contraseña" : "Mostrar contraseña"}
                    aria-pressed={showPassword}
                    className="absolute inset-y-0 right-0 flex items-center px-4 text-slate-400 transition hover:text-slate-700 focus-visible:outline-2 focus-visible:outline-offset-[-5px] focus-visible:outline-indigo-500"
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
                className="mt-2 flex h-14 w-full items-center justify-center gap-2 rounded-xl bg-indigo-600 px-5 text-[15px] font-semibold text-white shadow-lg shadow-indigo-600/20 transition hover:bg-indigo-700 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-600 disabled:cursor-not-allowed disabled:opacity-70"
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
                <div className="my-8 flex items-center gap-4">
                  <span className="h-px flex-1 bg-slate-200" />
                  <span className="text-xs font-medium uppercase tracking-wider text-slate-400">
                    O continúa con
                  </span>
                  <span className="h-px flex-1 bg-slate-200" />
                </div>

                <GoogleLoginButton />

                <p className="text-center text-xs leading-5 text-slate-400">
                  Acceso seguro con tu cuenta de Google o tus credenciales de JChat.
                </p>
              </>
            )}
            <p className="mt-6 text-center text-sm text-slate-500">
              ¿Aún no tienes cuenta?{" "}
              <Link
                href="/register"
                className="font-semibold text-indigo-600 transition hover:text-indigo-700"
              >
                Crear cuenta
              </Link>
            </p>
              </>
            )}

            {setupStatus?.qrLoginEnabled && (
              <button
                className="mt-6 flex h-12 w-full items-center justify-center gap-2 rounded-xl border border-slate-200 bg-white px-4 text-sm font-semibold text-slate-700 transition hover:border-indigo-200 hover:bg-indigo-50/50 hover:text-indigo-700"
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
              <p className="mt-5 text-center text-sm text-slate-500">
                ¿Aún no tienes cuenta?{" "}
                <Link
                  href="/register"
                  className="font-semibold text-indigo-600 transition hover:text-indigo-700"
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
