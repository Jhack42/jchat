"use client";

import Link from "next/link";
import Image from "next/image";
import {
  ArrowLeft,
  ArrowRight,
  BadgeCheck,
  CircleAlert,
  LoaderCircle,
  MailCheck,
  ShieldCheck,
} from "lucide-react";
import { useEffect, useRef, useState } from "react";

type VerificationResponse = {
  success: boolean;
  message: string;
};

function isVerificationResponse(value: unknown): value is VerificationResponse {
  return (
    typeof value === "object" &&
    value !== null &&
    "success" in value &&
    typeof value.success === "boolean" &&
    "message" in value &&
    typeof value.message === "string"
  );
}

export default function EmailVerificationPage({
  requireType = true,
}: {
  requireType?: boolean;
}) {
  const [state, setState] = useState<"ready" | "loading" | "success" | "error">(
    "ready",
  );
  const [token, setToken] = useState<string | null>(null);
  const submitting = useRef(false);
  const [message, setMessage] = useState(
    "Confirma tu dirección de correo electrónico para activar la cuenta.",
  );

  useEffect(() => {
    const timer = window.setTimeout(() => {
      const params = new URLSearchParams(window.location.search);
      const verificationToken = params.get("token");
      const type = params.get("type");

      if ((requireType && type !== "verify-email") || !verificationToken) {
        setState("error");
        setMessage("El enlace de verificación no es válido.");
        return;
      }

      setToken(verificationToken);
    }, 0);

    return () => window.clearTimeout(timer);
  }, [requireType]);

  async function verifyEmail() {
    if (!token || submitting.current) return;
    submitting.current = true;
    setState("loading");

    try {
      const response = await fetch("/api/auth/verify-email", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ token }),
        cache: "no-store",
        signal: AbortSignal.timeout(15_000),
      });
      const result: unknown = await response.json();

      if (!isVerificationResponse(result)) {
        throw new Error(
          `El servidor devolvió una respuesta inválida (HTTP ${response.status}).`,
        );
      }

      if (!response.ok || !result.success) {
        setState("error");
        setMessage(result.message);
        return;
      }
      setState("success");
      setMessage(result.message);
    } catch (error) {
      setState("error");
      setMessage(
        error instanceof Error
          ? error.name === "TimeoutError"
            ? "La verificación tardó demasiado. Inténtalo otra vez."
            : error.message
          : "No se pudo verificar el correo electrónico.",
      );
    } finally {
      submitting.current = false;
    }
  }

  const isSuccess = state === "success";
  const isError = state === "error";

  const statusColor = isSuccess
    ? "border-emerald-100 bg-emerald-50 text-emerald-600"
    : isError
      ? "border-rose-100 bg-rose-50 text-rose-600"
      : "border-indigo-100 bg-indigo-50 text-indigo-600";

  const statusLabel =
    state === "ready"
      ? "Verificación de cuenta"
      : isSuccess
        ? "Verificación completada"
        : isError
          ? "No se pudo completar"
          : "Verificando correo";

  const heading =
    state === "ready"
      ? "Confirma tu correo"
      : isSuccess
        ? "Tu correo está confirmado"
        : isError
          ? "Revisa el enlace"
          : "Un momento, por favor";
  const StatusIcon =
    state === "ready"
      ? MailCheck
      : state === "success"
        ? BadgeCheck
        : state === "error"
          ? CircleAlert
          : LoaderCircle;

  return (
    <main className="relative isolate flex min-h-screen items-center justify-center overflow-hidden bg-[#f4f6fb] px-4 py-10 sm:px-6">
      <div
        aria-hidden="true"
        className="pointer-events-none absolute -left-40 -top-40 size-[30rem] rounded-full bg-indigo-300/30 blur-3xl"
      />
      <div
        aria-hidden="true"
        className="pointer-events-none absolute -bottom-48 -right-36 size-[32rem] rounded-full bg-sky-200/40 blur-3xl"
      />
      <div
        aria-hidden="true"
        className="pointer-events-none absolute inset-0 bg-[radial-gradient(circle_at_50%_0%,rgba(255,255,255,0.9),transparent_58%)]"
      />

      <section
        aria-busy={state === "loading"}
        aria-live="polite"
        className="relative w-full max-w-xl overflow-hidden rounded-[2rem] border border-white/80 bg-white/90 shadow-[0_36px_110px_-42px_rgba(27,39,76,0.35)] backdrop-blur-xl"
      >
        <div className="h-1.5 w-full bg-gradient-to-r from-indigo-500 via-violet-500 to-sky-400" />

        <div className="px-6 pb-8 pt-7 sm:px-12 sm:pb-12 sm:pt-9">
          <header className="flex items-center justify-between">
            <Link href="/" className="inline-flex items-center gap-2.5">
              <Image
                alt="JChat"
                className="size-10 rounded-xl shadow-lg shadow-indigo-600/20"
                height={40}
                src="/img/logo.png"
                width={40}
              />
              <span className="text-lg font-bold tracking-tight text-slate-950">
                jchat<span className="text-indigo-600">.</span>
              </span>
            </Link>
            <span className="hidden items-center gap-1.5 rounded-full border border-slate-200 bg-slate-50 px-3 py-1.5 text-xs font-medium text-slate-600 sm:inline-flex">
              <ShieldCheck aria-hidden="true" className="size-4 text-indigo-600" />
              Cuenta segura
            </span>
          </header>

          <div className="mx-auto mt-12 max-w-md text-center sm:mt-14">
            <div
              className={`mx-auto flex size-20 items-center justify-center rounded-[1.7rem] border shadow-sm ${statusColor}`}
            >
              <StatusIcon
                aria-hidden="true"
                className={`size-10 ${state === "loading" ? "animate-spin" : ""}`}
                strokeWidth={1.7}
              />
            </div>

            <p
              className={`mt-7 text-xs font-bold uppercase tracking-[0.19em] ${
                isSuccess
                  ? "text-emerald-700"
                  : isError
                    ? "text-rose-700"
                    : "text-indigo-700"
              }`}
            >
              {statusLabel}
            </p>
            <h1 className="mt-3 text-3xl font-semibold tracking-tight text-slate-950 sm:text-4xl">
              {heading}
            </h1>
            <p className="mx-auto mt-4 max-w-sm text-[15px] leading-7 text-slate-600">
              {message}
            </p>

            {state === "loading" && (
              <div
                aria-label="Verificando correo"
                className="mx-auto mt-8 h-1.5 w-36 overflow-hidden rounded-full bg-slate-100"
                role="progressbar"
              >
                <div className="h-full w-1/2 animate-pulse rounded-full bg-gradient-to-r from-indigo-500 to-sky-400" />
              </div>
            )}

            {state === "ready" && (
              <button
                className="mx-auto mt-9 inline-flex h-12 items-center justify-center gap-2 rounded-xl bg-indigo-600 px-6 text-sm font-semibold text-white shadow-lg shadow-indigo-600/20 transition hover:bg-indigo-700 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-600 disabled:cursor-not-allowed disabled:opacity-60"
                disabled={!token}
                onClick={() => void verifyEmail()}
                type="button"
              >
                Verificar mi correo electrónico
                <ArrowRight aria-hidden="true" className="size-4" />
              </button>
            )}

            {state !== "loading" && state !== "ready" && (
              <div className="mt-9 flex flex-col gap-3 sm:flex-row sm:justify-center">
                {isSuccess ? (
                  <Link
                    className="inline-flex h-12 items-center justify-center gap-2 rounded-xl bg-indigo-600 px-6 text-sm font-semibold text-white shadow-lg shadow-indigo-600/20 transition hover:bg-indigo-700 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-600"
                    href="/login"
                  >
                    Iniciar sesión
                    <ArrowRight aria-hidden="true" className="size-4" />
                  </Link>
                ) : (
                  <>
                    <Link
                      className="inline-flex h-12 items-center justify-center gap-2 rounded-xl bg-indigo-600 px-6 text-sm font-semibold text-white shadow-lg shadow-indigo-600/20 transition hover:bg-indigo-700 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-600"
                      href="/register"
                    >
                      Volver al registro
                      <ArrowRight aria-hidden="true" className="size-4" />
                    </Link>
                    <Link
                      className="inline-flex h-12 items-center justify-center gap-2 rounded-xl border border-slate-200 bg-white px-6 text-sm font-semibold text-slate-700 transition hover:bg-slate-50 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-600"
                      href="/"
                    >
                      <ArrowLeft aria-hidden="true" className="size-4" />
                      Ir al inicio
                    </Link>
                  </>
                )}
              </div>
            )}
          </div>

          <footer className="mt-12 border-t border-slate-100 pt-5 text-center text-xs text-slate-400 sm:mt-14">
            JChat · Conversaciones que se sienten cerca.
          </footer>
        </div>
      </section>
    </main>
  );
}
