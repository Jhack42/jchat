"use client";

import Image from "next/image";
import { useRouter } from "next/navigation";
import { Link, useTransitionRouter } from "next-view-transitions";
import { MailCheck, ShieldCheck, X } from "lucide-react";
import { sileo } from "sileo";
import { useEffect, useRef, useState, type FormEvent } from "react";
import { copyTextToClipboard } from "../../lib/copyTextToClipboard";
import { ThemeToggle } from "../../components/theme/ThemeToggle";

type RegisterResponse = {
  success: boolean;
  message: string;
  accountStatus?: "created" | "verification_pending";
  notificationTitle?: string;
  emailSent?: boolean;
  emailStatus?: "sent" | "failed" | "unknown";
  emailError?: string;
  errors?: Record<string, string>;
};

function isRegisterResponse(value: unknown): value is RegisterResponse {
  return (
    typeof value === "object" &&
    value !== null &&
    "success" in value &&
    typeof value.success === "boolean" &&
    "message" in value &&
    typeof value.message === "string" &&
    (!("accountStatus" in value) ||
      value.accountStatus === "created" ||
      value.accountStatus === "verification_pending") &&
    (!("notificationTitle" in value) ||
      typeof value.notificationTitle === "string") &&
    (!("emailSent" in value) || typeof value.emailSent === "boolean") &&
    (!("emailStatus" in value) ||
      value.emailStatus === "sent" ||
      value.emailStatus === "failed" ||
      value.emailStatus === "unknown") &&
    (!("emailError" in value) || typeof value.emailError === "string") &&
    (!("errors" in value) ||
      (typeof value.errors === "object" &&
        value.errors !== null &&
        Object.values(value.errors).every(
          (message) => typeof message === "string",
        )))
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

function showCopyableError(title: string, description: string) {
  sileo.error({
    title,
    description,
    duration: 12_000,
    button: {
      title: "Copiar error",
      onClick: () => {
        void copyTextToClipboard(`${title}: ${description}`)
          .then(() => {
            sileo.success({ title: "Error copiado" });
          })
          .catch(() => {
            sileo.error({
              title: "No se pudo copiar",
              description:
                "Tu navegador no permitió acceder al portapapeles. Inténtalo desde una conexión segura.",
            });
          });
      },
    },
  });
}

export default function RegisterPage() {
  const router = useRouter();
  const transitionRouter = useTransitionRouter();
  const [isCheckingSession, setIsCheckingSession] = useState(true);
  const [username, setUsername] = useState("");
  const [email, setEmail] = useState("");
  const [password, setPassword] = useState("");
  const [confirmPassword, setConfirmPassword] = useState("");
  const [termsAccepted, setTermsAccepted] = useState(false);
  const [isSubmitting, setIsSubmitting] = useState(false);
  const [isResendingVerification, setIsResendingVerification] = useState(false);
  const [verificationDialog, setVerificationDialog] = useState<{
    title: string;
    message: string;
    allowResend: boolean;
  } | null>(null);
  const verificationDialogRef = useRef<HTMLElement | null>(null);
  const restoreFocusRef = useRef<HTMLElement | null>(null);

  useEffect(() => {
    let active = true;

    async function checkSession() {
      try {
        const response = await fetch("/api/auth/check", {
          cache: "no-store",
          signal: AbortSignal.timeout(5_000),
        });
        if (response.ok) {
          const result: unknown = await response.json();
          if (active && isAuthenticatedResponse(result)) {
            router.replace("/");
            return;
          }
        }
      } catch {
        // Continue to the registration form if the session service is unavailable.
      }
      if (active) setIsCheckingSession(false);
    }

    void checkSession();
    return () => {
      active = false;
    };
  }, [router]);

  useEffect(() => {
    if (!verificationDialog) return;

    const previousOverflow = document.body.style.overflow;
    document.body.style.overflow = "hidden";
    const dialog = verificationDialogRef.current;

    dialog
      ?.querySelector<HTMLElement>("[data-dialog-initial-focus]")
      ?.focus();

    function handleKeyDown(event: KeyboardEvent) {
      if (event.key === "Escape") {
        setVerificationDialog(null);
        return;
      }

      if (event.key !== "Tab" || !dialog) return;

      const focusable = Array.from(
        dialog.querySelectorAll<HTMLElement>(
          'a[href], button:not([disabled]), [tabindex]:not([tabindex="-1"])',
        ),
      );
      const first = focusable[0];
      const last = focusable[focusable.length - 1];

      if (event.shiftKey && document.activeElement === first) {
        event.preventDefault();
        last?.focus();
      } else if (!event.shiftKey && document.activeElement === last) {
        event.preventDefault();
        first?.focus();
      }
    }

    window.addEventListener("keydown", handleKeyDown);
    return () => {
      document.body.style.overflow = previousOverflow;
      window.removeEventListener("keydown", handleKeyDown);
      restoreFocusRef.current?.focus();
    };
  }, [verificationDialog]);

  function showVerificationDialog(
    title: string,
    message: string,
    allowResend = false,
  ) {
    const activeElement = document.activeElement;
    if (activeElement instanceof HTMLElement) {
      restoreFocusRef.current = activeElement;
    }
    setVerificationDialog({ title, message, allowResend });
  }

  async function handleResendVerification() {
    setIsResendingVerification(true);

    try {
      const response = await fetch("/api/auth/resend-verification", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ email: email.trim() }),
        signal: AbortSignal.timeout(135_000),
      });

      let result: unknown;
      try {
        result = await response.json();
      } catch (error) {
        if (error instanceof SyntaxError) {
          throw new Error("El servidor devolvió una respuesta inválida.");
        }

        throw error;
      }

      if (!isRegisterResponse(result)) {
        showCopyableError(
          "No se pudo reenviar la verificación",
          "No se pudo interpretar la respuesta del servidor.",
        );
        return;
      }

      if (!response.ok || !result.success) {
        showCopyableError("No se pudo reenviar la verificación", result.message);
        return;
      }

      setVerificationDialog((current) =>
        current ? { ...current, message: result.message } : current,
      );
    } catch (error) {
      showCopyableError(
        "No se pudo reenviar la verificación",
        error instanceof Error && error.name === "TimeoutError"
          ? "La solicitud tardó demasiado. Inténtalo de nuevo."
          : error instanceof TypeError
            ? "No se pudo conectar. Revisa tu conexión e inténtalo otra vez."
            : error instanceof Error
              ? error.message
              : "Ocurrió un error inesperado. Inténtalo de nuevo.",
      );
    } finally {
      setIsResendingVerification(false);
    }
  }

  async function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();

    if (!/^[a-zA-Z0-9_]{3,50}$/.test(username.trim())) {
      showCopyableError(
        "Revisa tu nombre de usuario",
        "Usa de 3 a 50 letras, números o guiones bajos.",
      );
      return;
    }

    if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email.trim())) {
      showCopyableError("Correo no válido", "Escribe un correo electrónico válido.");
      return;
    }

    if (password.length < 6 || password.length > 100) {
      showCopyableError(
        "Revisa tu contraseña",
        "La contraseña debe tener entre 6 y 100 caracteres.",
      );
      return;
    }

    if (password !== confirmPassword) {
      showCopyableError(
        "Las contraseñas no coinciden",
        "Confirma la contraseña exactamente como la escribiste.",
      );
      return;
    }

    if (!termsAccepted) {
      showCopyableError(
        "Debes aceptar los términos",
        "Acepta los términos para poder crear tu cuenta.",
      );
      return;
    }

    setIsSubmitting(true);

    try {
      const response = await fetch("/api/auth/register", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          username: username.trim(),
          email: email.trim(),
          password,
          terms: termsAccepted,
        }),
        signal: AbortSignal.timeout(135_000),
      });

      let result: unknown;
      try {
        result = await response.json();
      } catch (error) {
        if (error instanceof SyntaxError) {
          throw new Error("El servidor devolvió una respuesta inválida.");
        }

        throw error;
      }

      if (!isRegisterResponse(result)) {
        showCopyableError(
          "No se pudo completar el registro",
          "No se pudo interpretar la respuesta del servidor.",
        );
        return;
      }

      if (!response.ok || !result.success) {
        const fieldErrors = result.errors
          ? Object.entries(result.errors)
              .map(([field, message]) => `${field}: ${message}`)
              .join("\n")
          : "";
        showCopyableError(
          "No se pudo crear la cuenta",
          [result.message, fieldErrors].filter(Boolean).join("\n"),
        );
        return;
      }

      setPassword("");
      setConfirmPassword("");
      if (result.accountStatus === "created") {
        transitionRouter.replace("/login");
        return;
      }

      const pendingEmailUnconfirmed =
        result.accountStatus === "verification_pending" &&
        result.emailStatus === "unknown";
      if (!pendingEmailUnconfirmed) {
        showVerificationDialog(
          result.notificationTitle ?? result.message,
          result.message,
          result.accountStatus === "verification_pending",
        );
      }
    } catch (error) {
      showCopyableError(
        "No se pudo crear la cuenta",
        error instanceof Error && error.name === "TimeoutError"
          ? "La solicitud tardó demasiado. Inténtalo de nuevo."
          : error instanceof TypeError
            ? "No se pudo conectar. Revisa tu conexión e inténtalo otra vez."
            : error instanceof Error
              ? error.message
              : "Ocurrió un error inesperado. Inténtalo de nuevo.",
      );
    } finally {
      setIsSubmitting(false);
    }
  }

  if (isCheckingSession) {
    return (
      <main className="flex min-h-screen items-center justify-center bg-[#eef1f7] p-4 dark:bg-[#0b141a]">
        <div
          className="flex items-center gap-3 text-sm text-slate-500 dark:text-[#8696a0]"
          role="status"
        >
          <span className="size-5 animate-spin rounded-full border-2 border-indigo-200 border-t-indigo-600" />
          Comprobando tu sesión…
        </div>
      </main>
    );
  }

  return (
    <main className="relative flex min-h-screen items-center justify-center overflow-hidden bg-[#eef1f7] p-4 transition-colors sm:p-6 lg:p-8 dark:bg-[#0b141a]">
      <div className="pointer-events-none absolute inset-0 bg-[radial-gradient(circle_at_15%_20%,rgba(99,102,241,0.12),transparent_28%),radial-gradient(circle_at_85%_80%,rgba(14,165,233,0.10),transparent_24%)] dark:opacity-60" />
      <div className="relative grid min-h-[min(720px,calc(100vh-3rem))] w-full max-w-6xl overflow-hidden rounded-[28px] border border-white/80 bg-white shadow-[0_30px_90px_-42px_rgba(15,23,42,0.45)] lg:grid-cols-[0.9fr_1.1fr] dark:border-[#26343b] dark:bg-[#111b21] dark:shadow-[0_30px_90px_-42px_rgba(0,0,0,0.8)]">
        <aside className="relative hidden overflow-hidden bg-[#11162b] px-12 py-12 text-white lg:flex lg:flex-col lg:justify-between xl:px-16 dark:bg-[#0d171c]">
          <div className="pointer-events-none absolute -right-36 -top-32 size-[26rem] rounded-full border border-white/[0.07]" />
          <div className="pointer-events-none absolute -bottom-48 -left-36 size-[32rem] rounded-full bg-indigo-500/10 blur-3xl" />

          <Link href="/login" className="relative z-10 inline-flex items-center gap-3">
            <Image
              alt="JChat"
              className="size-11 rounded-2xl shadow-lg shadow-indigo-950/25"
              height={44}
              src="/img/logo.png"
              width={44}
            />
            <span className="text-xl font-bold tracking-tight text-white">
              jchat<span className="text-indigo-400">.</span>
            </span>
          </Link>

          <div className="relative z-10 my-10">
            <div className="mb-7 inline-flex items-center gap-2 rounded-full border border-white/10 bg-white/[0.06] px-3.5 py-2 text-xs font-medium text-indigo-100">
              <span className="size-2 rounded-full bg-emerald-400" />
              Tu espacio empieza aquí
            </div>
            <h1 className="max-w-md text-4xl font-semibold leading-[1.12] tracking-tight xl:text-5xl">
              Conecta con
              <br />
              <span className="text-indigo-300">quienes importan.</span>
            </h1>
            <p className="mt-5 max-w-sm text-base leading-7 text-slate-300">
            Crea tu cuenta para empezar a conversar de forma privada y desde
            cualquier dispositivo.
            </p>
            <div className="mt-10 flex items-center gap-3 rounded-2xl border border-white/10 bg-white/[0.06] p-4">
              <div className="flex size-10 items-center justify-center rounded-xl bg-indigo-400/15 text-indigo-200">
                <ShieldCheck aria-hidden="true" className="size-5" />
              </div>
              <div>
                <p className="text-sm font-semibold text-white">
                  Tu privacidad es primero
                </p>
                <p className="mt-1 text-xs text-slate-400">
                  El administrador puede activar la verificación por correo.
                </p>
              </div>
            </div>
          </div>

          <p className="relative z-10 text-xs text-slate-500">
            JChat · Conversaciones que se sienten cerca.
          </p>
        </aside>

        <section className="relative flex items-center justify-center px-6 py-10 sm:px-12 lg:px-14 xl:px-16">
          <div className="absolute right-5 top-5 sm:right-7 sm:top-7">
            <ThemeToggle />
          </div>
          <div className="w-full max-w-md">
            <div className="mb-7 lg:hidden">
              <Link href="/login" className="inline-flex items-center gap-3">
                <Image
                  alt="JChat"
                  className="size-10 rounded-xl"
                  height={40}
                  src="/img/logo.png"
                  width={40}
                />
                <span className="text-xl font-bold tracking-tight text-slate-950 dark:text-[#e9edef]">
                  jchat<span className="text-indigo-500">.</span>
                </span>
              </Link>
            </div>

            <div className="mb-7">
              <p className="mb-3 text-xs font-bold uppercase tracking-[0.18em] text-indigo-600 dark:text-[#53c7a3]">
                Únete a JChat
              </p>
              <h2 className="text-3xl font-semibold tracking-tight text-slate-950 sm:text-[40px] dark:text-[#e9edef]">
                Crea tu cuenta
              </h2>
              <p className="mt-3 text-[15px] leading-6 text-slate-500 dark:text-[#8696a0]">
                El administrador puede activar la verificación por correo
                después de configurar el envío.
              </p>
            </div>

            <form className="space-y-4" onSubmit={handleSubmit} noValidate>
              <div>
                <label
                  htmlFor="username"
                  className="mb-2 block text-sm font-medium text-slate-700 dark:text-[#d1d7db]"
                >
                  Nombre de usuario
                </label>
                <input
                  id="username"
                  name="username"
                  type="text"
                  autoComplete="username"
                  autoCapitalize="none"
                  spellCheck={false}
                  value={username}
                  onChange={(event) => setUsername(event.target.value)}
                  placeholder="tu_usuario"
                  className="h-12 w-full rounded-xl border border-slate-200 bg-slate-50/80 px-4 text-[15px] text-slate-950 outline-none transition placeholder:text-slate-400 hover:border-slate-300 focus:border-indigo-400 focus:bg-white focus:ring-4 focus:ring-indigo-100 dark:border-[#374248] dark:bg-[#202c33] dark:text-[#e9edef] dark:placeholder:text-[#8696a0] dark:hover:border-[#46545d] dark:focus:border-[#00a884] dark:focus:bg-[#202c33] dark:focus:ring-[#00a884]/10"
                />
              </div>

              <div>
                <label
                  htmlFor="email"
                  className="mb-2 block text-sm font-medium text-slate-700 dark:text-[#d1d7db]"
                >
                  Correo electrónico
                </label>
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
                  className="h-12 w-full rounded-xl border border-slate-200 bg-slate-50/80 px-4 text-[15px] text-slate-950 outline-none transition placeholder:text-slate-400 hover:border-slate-300 focus:border-indigo-400 focus:bg-white focus:ring-4 focus:ring-indigo-100 dark:border-[#374248] dark:bg-[#202c33] dark:text-[#e9edef] dark:placeholder:text-[#8696a0] dark:hover:border-[#46545d] dark:focus:border-[#00a884] dark:focus:bg-[#202c33] dark:focus:ring-[#00a884]/10"
                />
              </div>

              <div>
                <label
                  htmlFor="password"
                  className="mb-2 block text-sm font-medium text-slate-700 dark:text-[#d1d7db]"
                >
                  Contraseña
                </label>
                <input
                  id="password"
                  name="password"
                  type="password"
                  autoComplete="new-password"
                  value={password}
                  onChange={(event) => setPassword(event.target.value)}
                  placeholder="Al menos 6 caracteres"
                  className="h-12 w-full rounded-xl border border-slate-200 bg-slate-50/80 px-4 text-[15px] text-slate-950 outline-none transition placeholder:text-slate-400 hover:border-slate-300 focus:border-indigo-400 focus:bg-white focus:ring-4 focus:ring-indigo-100 dark:border-[#374248] dark:bg-[#202c33] dark:text-[#e9edef] dark:placeholder:text-[#8696a0] dark:hover:border-[#46545d] dark:focus:border-[#00a884] dark:focus:bg-[#202c33] dark:focus:ring-[#00a884]/10"
                />
              </div>

              <div>
                <label
                  htmlFor="confirm-password"
                  className="mb-2 block text-sm font-medium text-slate-700 dark:text-[#d1d7db]"
                >
                  Confirmar contraseña
                </label>
                <input
                  id="confirm-password"
                  name="confirm-password"
                  type="password"
                  autoComplete="new-password"
                  value={confirmPassword}
                  onChange={(event) => setConfirmPassword(event.target.value)}
                  placeholder="Vuelve a escribir tu contraseña"
                  className="h-12 w-full rounded-xl border border-slate-200 bg-slate-50/80 px-4 text-[15px] text-slate-950 outline-none transition placeholder:text-slate-400 hover:border-slate-300 focus:border-indigo-400 focus:bg-white focus:ring-4 focus:ring-indigo-100 dark:border-[#374248] dark:bg-[#202c33] dark:text-[#e9edef] dark:placeholder:text-[#8696a0] dark:hover:border-[#46545d] dark:focus:border-[#00a884] dark:focus:bg-[#202c33] dark:focus:ring-[#00a884]/10"
                />
              </div>

              <label className="flex cursor-pointer items-start gap-3 pt-1 text-sm leading-5 text-slate-600 dark:text-[#aebac1]">
                <input
                  type="checkbox"
                  checked={termsAccepted}
                  onChange={(event) => setTermsAccepted(event.target.checked)}
                  className="mt-0.5 size-4 rounded border-slate-300 accent-indigo-600 focus:ring-indigo-500 dark:border-[#46545d]"
                />
                <span>
                  Acepto los términos de servicio y la política de privacidad.
                </span>
              </label>

              <div className="rounded-xl border border-indigo-100 bg-indigo-50/70 px-4 py-3 text-xs leading-5 text-indigo-800 dark:border-[#374248] dark:bg-[#202c33] dark:text-[#53c7a3]">
                Si esta es la primera cuenta de la instancia, recibirá el rol
                de administrador.
              </div>

              <button
                type="submit"
                disabled={isSubmitting}
                className="mt-2 flex h-13 w-full items-center justify-center gap-2 rounded-xl bg-indigo-600 px-5 text-[15px] font-semibold text-white shadow-lg shadow-indigo-600/20 transition hover:bg-indigo-700 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-600 disabled:cursor-not-allowed disabled:opacity-70 dark:bg-[#00a884] dark:text-[#062e25] dark:shadow-[#00a884]/10 dark:hover:bg-[#06cf9c] dark:focus-visible:outline-[#00a884]"
              >
                {isSubmitting ? (
                  <>
                    <span className="size-4 animate-spin rounded-full border-2 border-white/40 border-t-white" />
                    Creando cuenta…
                  </>
                ) : (
                  "Crear cuenta"
                )}
              </button>
            </form>

            <p className="mt-5 text-center text-sm text-slate-500 dark:text-[#8696a0]">
              ¿Ya tienes cuenta?{" "}
              <Link
                href="/login"
                className="font-semibold text-indigo-600 transition hover:text-indigo-700 dark:text-[#53c7a3] dark:hover:text-[#06cf9c]"
              >
                Inicia sesión
              </Link>
            </p>
          </div>
        </section>
      </div>
      {verificationDialog && (
        <div
          className="fixed inset-0 z-[100] flex items-center justify-center overflow-y-auto bg-slate-950/65 p-4 backdrop-blur-md sm:p-6 dark:bg-black/75"
          onMouseDown={(event) => {
            if (event.target === event.currentTarget) {
              setVerificationDialog(null);
            }
          }}
        >
          <section
            aria-labelledby="verification-dialog-title"
            aria-describedby="verification-dialog-message"
            aria-modal="true"
            className="relative my-auto w-full max-w-lg overflow-hidden rounded-[28px] border border-white/70 bg-white shadow-[0_32px_120px_-32px_rgba(15,23,42,0.55)] dark:border-[#26343b] dark:bg-[#111b21]"
            role="dialog"
            tabIndex={-1}
            ref={verificationDialogRef}
          >
            <div className="absolute inset-x-0 top-0 h-36 bg-gradient-to-br from-indigo-600 via-violet-600 to-sky-500" />
            <button
              aria-label="Cerrar"
              className="absolute right-5 top-5 z-10 flex size-10 items-center justify-center rounded-full border border-white/25 bg-white/15 text-white transition hover:bg-white/25 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-white"
              onClick={() => setVerificationDialog(null)}
              type="button"
            >
              <X aria-hidden="true" className="size-5" />
            </button>

            <div className="relative px-7 pb-8 pt-10 text-center sm:px-10 sm:pb-10">
              <div className="mx-auto flex size-20 items-center justify-center rounded-[1.65rem] border border-white/30 bg-white/15 text-white shadow-xl shadow-indigo-950/15 backdrop-blur">
                <MailCheck aria-hidden="true" className="size-10" strokeWidth={1.7} />
              </div>
              <p className="mt-7 text-xs font-bold uppercase tracking-[0.2em] text-indigo-600 dark:text-[#53c7a3]">
                JChat · Verificación de cuenta
              </p>
              <h2
                className="mt-3 text-3xl font-semibold tracking-tight text-slate-950 sm:text-4xl dark:text-[#e9edef]"
                id="verification-dialog-title"
              >
                {verificationDialog.title}
              </h2>
              <p
                className="mx-auto mt-4 max-w-sm text-[15px] leading-7 text-slate-600 dark:text-[#aebac1]"
                id="verification-dialog-message"
              >
                {verificationDialog.message}
              </p>

              {verificationDialog.allowResend && (
                <button
                  data-dialog-initial-focus
                  className="mt-8 inline-flex h-12 w-full items-center justify-center gap-2 rounded-xl border border-indigo-200 bg-indigo-50 px-6 text-sm font-semibold text-indigo-700 transition hover:bg-indigo-100 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-600 disabled:cursor-not-allowed disabled:opacity-70 dark:border-[#374248] dark:bg-[#202c33] dark:text-[#53c7a3] dark:hover:bg-[#2a3942]"
                  disabled={isResendingVerification}
                  onClick={() => void handleResendVerification()}
                  type="button"
                >
                  {isResendingVerification && (
                    <span className="size-4 animate-spin rounded-full border-2 border-indigo-300 border-t-indigo-700" />
                  )}
                  {isResendingVerification
                    ? "Enviando…"
                    : "Reenviar correo de verificación"}
                </button>
              )}
              <button
                data-dialog-initial-focus={!verificationDialog.allowResend || undefined}
                className={`${verificationDialog.allowResend ? "mt-3" : "mt-8"} inline-flex h-12 w-full items-center justify-center rounded-xl bg-indigo-600 px-6 text-sm font-semibold text-white shadow-lg shadow-indigo-600/20 transition hover:bg-indigo-700 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-600 dark:bg-[#00a884] dark:text-[#062e25] dark:hover:bg-[#06cf9c]`}
                onClick={() => setVerificationDialog(null)}
                type="button"
              >
                Entendido
              </button>
            </div>
          </section>
        </div>
      )}
    </main>
  );
}
