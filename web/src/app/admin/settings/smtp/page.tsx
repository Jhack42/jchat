"use client";

import {
  CircleAlert,
  Copy,
  Eye,
  EyeOff,
  LoaderCircle,
  Mail,
  Save,
  Settings2,
  Send,
  ShieldCheck,
  Terminal,
} from "lucide-react";
import { sileo } from "sileo";
import { useEffect, useState, type FormEvent } from "react";
import { copyTextToClipboard } from "../../../../lib/copyTextToClipboard";

type Settings = {
  from: string;
  host: string;
  port: number;
  username: string;
  startTls: "DISABLED" | "OPTIONAL" | "REQUIRED";
  timeoutSeconds: number;
  mock: boolean;
  login: "DISABLED" | "NONE" | "REQUIRED" | "XOAUTH2";
  tls: boolean;
  authMethods: string;
  verificationEnabled: boolean;
  smtpTested: boolean;
  passwordConfigured: boolean;
  updatedAt: string | null;
};

type SettingsForm = Omit<
  Settings,
  "port" | "timeoutSeconds" | "smtpTested" | "passwordConfigured" | "updatedAt"
> & {
  port: string;
  timeoutSeconds: string;
};

type MailProvider = "manual" | "gmail" | "outlook";

type SmtpSendConsole = {
  status: string;
  message: string;
  diagnostic: string;
  timestamp: string;
};

const initialForm: SettingsForm = {
  from: "",
  host: "",
  port: "587",
  username: "",
  startTls: "REQUIRED",
  timeoutSeconds: "5",
  mock: false,
  login: "REQUIRED",
  tls: false,
  authMethods: "PLAIN LOGIN",
  verificationEnabled: false,
};

function getProvider(host: string): MailProvider {
  const normalizedHost = host.trim().toLowerCase();
  if (normalizedHost === "smtp.gmail.com") return "gmail";
  if (
    normalizedHost === "smtp.office365.com" ||
    normalizedHost === "smtp-mail.outlook.com"
  ) {
    return "outlook";
  }
  return "manual";
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null;
}

function isSettings(value: unknown): value is Settings {
  return (
    isRecord(value) &&
    typeof value.from === "string" &&
    typeof value.host === "string" &&
    typeof value.port === "number" &&
    typeof value.username === "string" &&
    (value.startTls === "DISABLED" ||
      value.startTls === "OPTIONAL" ||
      value.startTls === "REQUIRED") &&
    typeof value.timeoutSeconds === "number" &&
    typeof value.mock === "boolean" &&
    (value.login === "DISABLED" ||
      value.login === "NONE" ||
      value.login === "REQUIRED" ||
      value.login === "XOAUTH2") &&
    typeof value.tls === "boolean" &&
    typeof value.authMethods === "string" &&
    typeof value.verificationEnabled === "boolean" &&
    typeof value.smtpTested === "boolean" &&
    typeof value.passwordConfigured === "boolean" &&
    (typeof value.updatedAt === "string" || value.updatedAt === null)
  );
}

async function readJson(response: Response): Promise<unknown> {
  try {
    return await response.json();
  } catch (error) {
    if (error instanceof SyntaxError) {
      throw new Error("El servidor devolvió una respuesta inválida.");
    }
    throw error;
  }
}

function responseMessage(value: unknown, fallback: string) {
  return isRecord(value) && typeof value.message === "string"
    ? value.message
    : fallback;
}

function responseDiagnostic(value: unknown) {
  if (!isRecord(value) || typeof value.diagnostic !== "string") return null;
  const diagnostic = value.diagnostic.trim();
  return diagnostic || null;
}

function normalizeSmtpPassword(value: string) {
  return value.replace(/[^\p{L}]/gu, "");
}

export default function SettingsPage() {
  const [form, setForm] = useState<SettingsForm>(initialForm);
  const [provider, setProvider] = useState<MailProvider>("manual");
  const [password, setPassword] = useState("");
  const [showPassword, setShowPassword] = useState(false);
  const [passwordConfigured, setPasswordConfigured] = useState(false);
  const [smtpTested, setSmtpTested] = useState(false);
  const [testConfirmed, setTestConfirmed] = useState(false);
  const [testMessage, setTestMessage] = useState("");
  const [sendConsole, setSendConsole] = useState<SmtpSendConsole | null>(null);
  const [isLoading, setIsLoading] = useState(true);
  const [isSaving, setIsSaving] = useState(false);
  const [isTesting, setIsTesting] = useState(false);
  const [isSaved, setIsSaved] = useState(false);
  const [canConfigure, setCanConfigure] = useState(false);
  const [errorMessage, setErrorMessage] = useState("");

  useEffect(() => {
    async function loadSettings() {
      try {
        const response = await fetch("/api/admin/smtp", {
          cache: "no-store",
          signal: AbortSignal.timeout(15_000),
        });
        const result: unknown = await readJson(response);
        if (!response.ok) {
          throw new Error(responseMessage(result, "No se pudo cargar la configuración."));
        }
        if (!isRecord(result) || !isSettings(result.settings)) {
          throw new Error("La respuesta de configuración no tiene un formato válido.");
        }

        const settings = result.settings;
        setForm({
          from: settings.from,
          host: settings.host,
          port: String(settings.port),
          username: settings.username,
          startTls: settings.startTls,
          timeoutSeconds: String(settings.timeoutSeconds),
          mock: settings.mock,
          login: settings.login,
          tls: settings.tls,
          authMethods: settings.authMethods,
          verificationEnabled: settings.verificationEnabled,
        });
        setProvider(getProvider(settings.host));
        setPasswordConfigured(settings.passwordConfigured);
        setSmtpTested(settings.smtpTested);
        setTestConfirmed(settings.verificationEnabled && settings.smtpTested);
        setIsSaved(settings.host.length > 0);
        setCanConfigure(true);
      } catch (error) {
        setErrorMessage(
          error instanceof Error ? error.message : "No se pudo cargar la configuración.",
        );
      } finally {
        setIsLoading(false);
      }
    }

    void loadSettings();
  }, []);

  function updateForm<K extends keyof SettingsForm>(key: K, value: SettingsForm[K]) {
    setForm((current) => ({
      ...current,
      [key]: value,
      ...(key === "verificationEnabled" ? {} : { verificationEnabled: false }),
    }));
    setIsSaved(false);
    if (key !== "verificationEnabled") {
      setSmtpTested(false);
      setTestConfirmed(false);
      setTestMessage("");
    }
  }

  function selectProvider(nextProvider: MailProvider) {
    setProvider(nextProvider);
    if (nextProvider === "manual") return;

    setForm((current) => ({
      ...current,
      host: nextProvider === "gmail" ? "smtp.gmail.com" : "smtp.office365.com",
      port: "587",
      username: current.from,
      startTls: "REQUIRED",
      timeoutSeconds: "5",
      mock: false,
      login: "REQUIRED",
      tls: false,
      authMethods: "PLAIN LOGIN",
      verificationEnabled: false,
    }));
    setIsSaved(false);
    setSmtpTested(false);
    setTestConfirmed(false);
    setTestMessage("");
  }

  function updateProviderEmail(value: string) {
    setForm((current) => ({
      ...current,
      from: value,
      username: value,
      verificationEnabled: false,
    }));
    setIsSaved(false);
    setSmtpTested(false);
    setTestConfirmed(false);
    setTestMessage("");
  }

  async function handleSave(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (form.verificationEnabled && !testConfirmed) {
      const message =
        "Confirma que recibiste el correo de prueba antes de exigir verificación.";
      setErrorMessage(message);
      return;
    }

    setIsSaving(true);
    setErrorMessage("");
    setTestMessage("");

    try {
      const response = await fetch("/api/admin/smtp", {
        method: "PUT",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          ...form,
          port: Number(form.port),
          timeoutSeconds: Number(form.timeoutSeconds),
          password: normalizeSmtpPassword(password),
        }),
        signal: AbortSignal.timeout(15_000),
      });
      const result: unknown = await readJson(response);
      if (!response.ok || !isRecord(result) || result.success !== true) {
        throw new Error(responseMessage(result, "No se pudo guardar la configuración."));
      }
      if (!isSettings(result.settings)) {
        throw new Error("La respuesta guardada no tiene un formato válido.");
      }

      setPassword("");
      setPasswordConfigured(result.settings.passwordConfigured);
      setSmtpTested(result.settings.smtpTested);
      setTestConfirmed(result.settings.verificationEnabled);
      setIsSaved(true);
      sileo.success({ title: "Configuración SMTP guardada" });
    } catch (error) {
      const message =
        error instanceof Error ? error.message : "No se pudo guardar la configuración.";
      setErrorMessage(message);
      sileo.error({ title: "Error al guardar", description: message });
    } finally {
      setIsSaving(false);
    }
  }

  async function handleTestEmail() {
    setIsTesting(true);
    setErrorMessage("");
    setTestMessage("");
    setSendConsole(null);
    let responseStatus = "Sin respuesta HTTP";
    let diagnostic: string | null = null;

    try {
      const response = await fetch("/api/admin/smtp/test", {
        method: "POST",
        signal: AbortSignal.timeout(135_000),
      });
      responseStatus = `${response.status} ${response.statusText}`.trim();
      const result: unknown = await readJson(response);
      if (!response.ok || !isRecord(result) || result.success !== true) {
        diagnostic = responseDiagnostic(result);
        throw new Error(responseMessage(result, "No se pudo enviar el correo de prueba."));
      }
      setSmtpTested(true);
      setTestConfirmed(false);
      const message = responseMessage(result, "Correo de prueba enviado.");
      setTestMessage(`${message} Revisa tu bandeja de entrada y confirma abajo.`);
      sileo.success({ title: message });
    } catch (error) {
      setSmtpTested(false);
      setTestConfirmed(false);
      const message =
        error instanceof Error ? error.message : "No se pudo enviar el correo de prueba.";
      setErrorMessage(message);
      setSendConsole({
        status: responseStatus,
        message,
        diagnostic: diagnostic ?? message,
        timestamp: new Date().toLocaleString("es-ES"),
      });
      sileo.error({ title: "Falló la prueba SMTP", description: message });
    } finally {
      setIsTesting(false);
    }
  }

  async function handleCopySendConsole() {
    if (!sendConsole) return;

    const text = [
      "JChat — diagnóstico de prueba SMTP",
      `HTTP: ${sendConsole.status}`,
      `Fecha: ${sendConsole.timestamp}`,
      `Resultado: ${sendConsole.message}`,
      "",
      "Diagnóstico técnico:",
      sendConsole.diagnostic,
      "",
      "Las credenciales y direcciones sensibles se ocultan del diagnóstico.",
    ].join("\n");

    try {
      await copyTextToClipboard(text);
      sileo.success({ title: "Diagnóstico copiado" });
    } catch (error) {
      const message =
        error instanceof Error ? error.message : "El navegador no permitió copiar el texto.";
      sileo.error({ title: "No se pudo copiar", description: message });
    }
  }

  return (
    <div
      className={`grid items-start gap-6 p-4 sm:p-7 lg:p-10 ${
        sendConsole ? "xl:grid-cols-[minmax(0,1fr)_390px]" : ""
      }`}
    >
      <section
        className={`w-full max-w-4xl rounded-3xl border border-slate-200/80 bg-white p-6 shadow-sm dark:border-[#26343b] dark:bg-[#111b21] sm:p-9 ${
          sendConsole ? "" : "mx-auto"
        }`}
      >
        <div className="flex size-12 items-center justify-center rounded-2xl bg-indigo-50 text-indigo-600 dark:bg-indigo-950/50 dark:text-indigo-300">
          <Mail aria-hidden="true" className="size-6" />
        </div>
        <h1 className="mt-6 text-2xl font-semibold tracking-tight text-slate-950 dark:text-[#e9edef]">
          Correo y verificación
        </h1>
        <p className="mt-2 max-w-2xl text-sm leading-6 text-slate-500 dark:text-[#aebac1] sm:text-base">
          Configura el servidor SMTP. Las credenciales se guardan cifradas y la
          contraseña nunca se vuelve a mostrar.
        </p>

        {isLoading ? (
          <div className="mt-10 flex items-center gap-3 text-sm text-slate-500 dark:text-[#aebac1]">
            <LoaderCircle aria-hidden="true" className="size-5 animate-spin text-current" />
            Cargando configuración…
          </div>
        ) : canConfigure ? (
          <form className="mt-8 space-y-8" onSubmit={handleSave}>
            {errorMessage && (
              <p
                className="rounded-xl border border-rose-200 bg-rose-50 px-4 py-3 text-sm text-rose-700 dark:border-rose-900/70 dark:bg-rose-950/40 dark:text-rose-300"
                role="alert"
              >
                {errorMessage}
              </p>
            )}

            <div className="flex flex-col gap-3 rounded-2xl border border-indigo-100 bg-indigo-50/60 p-4 dark:border-indigo-900/70 dark:bg-[#18262d] sm:flex-row sm:items-center sm:justify-between">
              <div className="space-y-1">
                <p className="text-sm font-semibold text-slate-900 dark:text-[#e9edef]">
                  Verifica que el correo se envíe
                </p>
                <p className="text-xs leading-5 text-slate-600 dark:text-[#aebac1]">
                  {form.mock
                    ? "Desactiva el modo de prueba para enviar un correo real."
                    : !isSaved
                      ? "Guarda la configuración antes de verificar."
                      : "Enviaremos un correo de prueba a la cuenta del administrador. Confirma su recepción antes de activar la verificación."}
                </p>
                {testMessage && (
                  <p
                    className="pt-1 text-xs leading-5 text-emerald-800 dark:text-emerald-300"
                    role="status"
                  >
                    {testMessage}
                  </p>
                )}
                {smtpTested && !form.mock && (
                  <label className="flex items-start gap-2 pt-2 text-xs leading-5 text-slate-700 dark:text-[#d1d7db]">
                    <input
                      checked={testConfirmed}
                      className="mt-0.5 size-4 accent-emerald-600"
                      disabled={isTesting}
                      onChange={(event) => {
                        setTestConfirmed(event.target.checked);
                        setIsSaved(false);
                      }}
                      type="checkbox"
                    />
                    <span>Confirmo que recibí el correo de prueba y funciona correctamente.</span>
                  </label>
                )}
              </div>
              <button
                className="inline-flex h-11 shrink-0 items-center justify-center gap-2 rounded-xl bg-indigo-600 px-4 text-sm font-semibold text-white transition hover:bg-indigo-700 disabled:cursor-not-allowed disabled:opacity-60"
                disabled={!isSaved || form.mock || isSaving || isTesting}
                onClick={() => void handleTestEmail()}
                type="button"
              >
                {isTesting ? (
                  <LoaderCircle aria-hidden="true" className="size-4 animate-spin" />
                ) : (
                  <Send aria-hidden="true" className="size-4" />
                )}
                {isTesting ? "Enviando prueba…" : "Enviar correo de prueba"}
              </button>
            </div>

            <fieldset
              className="space-y-3"
              disabled={isSaving || isTesting}
            >
              <legend className="mb-3 text-sm font-semibold text-slate-800 dark:text-[#e9edef]">
                Elige cómo configurar el correo
              </legend>
              <div className="grid gap-3 sm:grid-cols-3">
                {(
                  [
                    ["gmail", "Google / Gmail", "smtp.gmail.com · Puerto 587"],
                    ["outlook", "Outlook / Microsoft 365", "smtp.office365.com · Puerto 587"],
                    ["manual", "Configuración manual", "Introduce los datos de tu servidor"],
                  ] as const
                ).map(([value, title, description]) => (
                  <button
                    aria-pressed={provider === value}
                    className={`rounded-2xl border p-4 text-left transition ${
                      provider === value
                        ? "border-indigo-400 bg-indigo-50 ring-2 ring-indigo-100 dark:border-indigo-400 dark:bg-indigo-950/40 dark:ring-indigo-900/60"
                        : "border-slate-200 bg-white hover:border-slate-300 hover:bg-slate-50 dark:border-[#374248] dark:bg-[#202c33] dark:hover:border-[#4b5a61] dark:hover:bg-[#26343b]"
                    }`}
                    key={value}
                    onClick={() => selectProvider(value)}
                    type="button"
                  >
                    <span className="flex items-center gap-2 text-sm font-semibold text-slate-900 dark:text-[#e9edef]">
                      {value === "manual" ? (
                        <Settings2 aria-hidden="true" className="size-4 text-indigo-600 dark:text-indigo-300" />
                      ) : (
                        <Mail aria-hidden="true" className="size-4 text-indigo-600 dark:text-indigo-300" />
                      )}
                      {title}
                    </span>
                    <span className="mt-2 block text-xs leading-5 text-slate-500 dark:text-[#aebac1]">
                      {description}
                    </span>
                  </button>
                ))}
              </div>
              <p className="text-xs leading-5 text-slate-500 dark:text-[#aebac1]">
                Puedes editar todos los valores después de elegir un proveedor.
                Gmail requiere una contraseña de aplicación; no uses la contraseña
                normal de tu cuenta.
              </p>
            </fieldset>

            <fieldset className="grid gap-5 sm:grid-cols-2" disabled={isSaving || isTesting}>
              <legend className="mb-1 text-sm font-semibold text-slate-800 dark:text-[#e9edef]">
                Servidor SMTP
              </legend>
              {provider === "manual" ? (
                <>
                  <label className="block text-sm font-medium text-slate-700 dark:text-[#d1d7db]">
                    Correo remitente
                    <input
                      autoComplete="email"
                      className="mt-2 h-11 w-full rounded-xl border border-slate-200 bg-slate-50 px-3 text-sm text-slate-900 outline-none placeholder:text-slate-400 focus:border-indigo-400 focus:bg-white focus:ring-4 focus:ring-indigo-100 dark:border-[#374248] dark:bg-[#202c33] dark:text-[#e9edef] dark:placeholder:text-[#8696a0] dark:focus:bg-[#26343b] dark:focus:ring-indigo-900/50 dark:[color-scheme:dark]"
                      onChange={(event) => updateForm("from", event.target.value)}
                      required
                      type="email"
                      value={form.from}
                    />
                  </label>
                  <label className="block text-sm font-medium text-slate-700 dark:text-[#d1d7db]">
                    Usuario SMTP
                    <input
                      autoCapitalize="none"
                      autoComplete="username"
                      className="mt-2 h-11 w-full rounded-xl border border-slate-200 bg-slate-50 px-3 text-sm text-slate-900 outline-none placeholder:text-slate-400 focus:border-indigo-400 focus:bg-white focus:ring-4 focus:ring-indigo-100 dark:border-[#374248] dark:bg-[#202c33] dark:text-[#e9edef] dark:placeholder:text-[#8696a0] dark:focus:bg-[#26343b] dark:focus:ring-indigo-900/50 dark:[color-scheme:dark]"
                      onChange={(event) => updateForm("username", event.target.value)}
                      type="text"
                      value={form.username}
                    />
                  </label>
                </>
              ) : (
                <label className="block text-sm font-medium text-slate-700 dark:text-[#d1d7db] sm:col-span-2">
                  Correo electrónico (remitente y usuario SMTP)
                  <input
                    autoComplete="email"
                    className="mt-2 h-11 w-full rounded-xl border border-slate-200 bg-slate-50 px-3 text-sm text-slate-900 outline-none placeholder:text-slate-400 focus:border-indigo-400 focus:bg-white focus:ring-4 focus:ring-indigo-100 dark:border-[#374248] dark:bg-[#202c33] dark:text-[#e9edef] dark:placeholder:text-[#8696a0] dark:focus:bg-[#26343b] dark:focus:ring-indigo-900/50 dark:[color-scheme:dark]"
                    onChange={(event) => updateProviderEmail(event.target.value)}
                    required
                    type="email"
                    value={form.from}
                  />
                </label>
              )}
              <label className="block text-sm font-medium text-slate-700 dark:text-[#d1d7db]">
                Host SMTP
                <input
                  autoCapitalize="none"
                  autoComplete="off"
                  className="mt-2 h-11 w-full rounded-xl border border-slate-200 bg-slate-50 px-3 text-sm text-slate-900 outline-none placeholder:text-slate-400 focus:border-indigo-400 focus:bg-white focus:ring-4 focus:ring-indigo-100 dark:border-[#374248] dark:bg-[#202c33] dark:text-[#e9edef] dark:placeholder:text-[#8696a0] dark:focus:bg-[#26343b] dark:focus:ring-indigo-900/50 dark:[color-scheme:dark]"
                  onChange={(event) => updateForm("host", event.target.value)}
                  placeholder="smtp.gmail.com"
                  required
                  value={form.host}
                />
              </label>
              <label className="block text-sm font-medium text-slate-700 dark:text-[#d1d7db]">
                Puerto
                <input
                  className="mt-2 h-11 w-full rounded-xl border border-slate-200 bg-slate-50 px-3 text-sm text-slate-900 outline-none placeholder:text-slate-400 focus:border-indigo-400 focus:bg-white focus:ring-4 focus:ring-indigo-100 dark:border-[#374248] dark:bg-[#202c33] dark:text-[#e9edef] dark:placeholder:text-[#8696a0] dark:focus:bg-[#26343b] dark:focus:ring-indigo-900/50 dark:[color-scheme:dark]"
                  max="65535"
                  min="1"
                  onChange={(event) => updateForm("port", event.target.value)}
                  required
                  type="number"
                  value={form.port}
                />
              </label>
              <label className="block text-sm font-medium text-slate-700 dark:text-[#d1d7db] sm:col-span-2">
                Contraseña SMTP
                <div className="relative mt-2">
                  <input
                    autoComplete="new-password"
                    className="h-11 w-full rounded-xl border border-slate-200 bg-slate-50 px-3 pr-11 text-sm text-slate-900 outline-none placeholder:text-slate-400 focus:border-indigo-400 focus:bg-white focus:ring-4 focus:ring-indigo-100 dark:border-[#374248] dark:bg-[#202c33] dark:text-[#e9edef] dark:placeholder:text-[#8696a0] dark:focus:bg-[#26343b] dark:focus:ring-indigo-900/50 dark:[color-scheme:dark]"
                    onChange={(event) => {
                      setPassword(normalizeSmtpPassword(event.target.value));
                      setIsSaved(false);
                      setSmtpTested(false);
                      setTestConfirmed(false);
                      setForm((current) => ({ ...current, verificationEnabled: false }));
                    }}
                    placeholder={
                      passwordConfigured
                        ? "Deja vacío para conservar la contraseña actual"
                        : "Contraseña de aplicación SMTP"
                    }
                    type={showPassword ? "text" : "password"}
                    value={password}
                  />
                  <button
                    aria-label={showPassword ? "Ocultar contraseña SMTP" : "Mostrar contraseña SMTP"}
                    aria-pressed={showPassword}
                    className="absolute inset-y-0 right-0 inline-flex w-11 items-center justify-center rounded-r-xl text-slate-500 transition hover:text-slate-800 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-indigo-400 dark:text-[#8696a0] dark:hover:text-[#e9edef]"
                    onClick={() => setShowPassword((visible) => !visible)}
                    type="button"
                  >
                    {showPassword ? (
                      <EyeOff aria-hidden="true" className="size-4" />
                    ) : (
                      <Eye aria-hidden="true" className="size-4" />
                    )}
                  </button>
                </div>
                <span className="mt-1 block text-xs font-normal text-slate-500 dark:text-[#aebac1]">
                  {passwordConfigured && !password
                    ? "Hay una contraseña cifrada guardada. Si la reemplazas, solo se conservarán letras."
                    : "Se requiere para servidores con autenticación. Se conservarán solo las letras."}
                </span>
              </label>

              <label className="block text-sm font-medium text-slate-700 dark:text-[#d1d7db]">
                STARTTLS
                <select
                  className="mt-2 h-11 w-full rounded-xl border border-slate-200 bg-slate-50 px-3 text-sm text-slate-900 outline-none placeholder:text-slate-400 focus:border-indigo-400 focus:bg-white focus:ring-4 focus:ring-indigo-100 dark:border-[#374248] dark:bg-[#202c33] dark:text-[#e9edef] dark:placeholder:text-[#8696a0] dark:focus:bg-[#26343b] dark:focus:ring-indigo-900/50 dark:[color-scheme:dark]"
                  onChange={(event) =>
                    updateForm("startTls", event.target.value as SettingsForm["startTls"])
                  }
                  value={form.startTls}
                >
                  <option value="REQUIRED">Requerido</option>
                  <option value="OPTIONAL">Opcional</option>
                  <option value="DISABLED">Desactivado</option>
                </select>
              </label>
              <label className="block text-sm font-medium text-slate-700 dark:text-[#d1d7db]">
                Autenticación SMTP
                <select
                  className="mt-2 h-11 w-full rounded-xl border border-slate-200 bg-slate-50 px-3 text-sm text-slate-900 outline-none placeholder:text-slate-400 focus:border-indigo-400 focus:bg-white focus:ring-4 focus:ring-indigo-100 dark:border-[#374248] dark:bg-[#202c33] dark:text-[#e9edef] dark:placeholder:text-[#8696a0] dark:focus:bg-[#26343b] dark:focus:ring-indigo-900/50 dark:[color-scheme:dark]"
                  onChange={(event) =>
                    updateForm("login", event.target.value as SettingsForm["login"])
                  }
                  value={form.login}
                >
                  <option value="REQUIRED">Requerida</option>
                  <option value="DISABLED">Desactivada</option>
                  <option value="NONE">Ninguna</option>
                  <option value="XOAUTH2">XOAUTH2</option>
                </select>
              </label>
              <label className="block text-sm font-medium text-slate-700 dark:text-[#d1d7db]">
                Métodos de autenticación
                <input
                  autoCapitalize="characters"
                  className="mt-2 h-11 w-full rounded-xl border border-slate-200 bg-slate-50 px-3 text-sm text-slate-900 outline-none placeholder:text-slate-400 focus:border-indigo-400 focus:bg-white focus:ring-4 focus:ring-indigo-100 dark:border-[#374248] dark:bg-[#202c33] dark:text-[#e9edef] dark:placeholder:text-[#8696a0] dark:focus:bg-[#26343b] dark:focus:ring-indigo-900/50 dark:[color-scheme:dark]"
                  onChange={(event) => updateForm("authMethods", event.target.value)}
                  placeholder="PLAIN LOGIN"
                  required
                  value={form.authMethods}
                />
              </label>
              <label className="block text-sm font-medium text-slate-700 dark:text-[#d1d7db]">
                Tiempo de espera (segundos)
                <input
                  className="mt-2 h-11 w-full rounded-xl border border-slate-200 bg-slate-50 px-3 text-sm text-slate-900 outline-none placeholder:text-slate-400 focus:border-indigo-400 focus:bg-white focus:ring-4 focus:ring-indigo-100 dark:border-[#374248] dark:bg-[#202c33] dark:text-[#e9edef] dark:placeholder:text-[#8696a0] dark:focus:bg-[#26343b] dark:focus:ring-indigo-900/50 dark:[color-scheme:dark]"
                  max="120"
                  min="1"
                  onChange={(event) => updateForm("timeoutSeconds", event.target.value)}
                  required
                  type="number"
                  value={form.timeoutSeconds}
                />
              </label>
            </fieldset>

            <fieldset className="space-y-4" disabled={isSaving || isTesting}>
              <legend className="mb-3 text-sm font-semibold text-slate-800 dark:text-[#e9edef]">
                Seguridad y verificación
              </legend>
              <label className="flex items-start gap-3 rounded-xl border border-slate-200 p-4 dark:border-[#374248]">
                <input
                  checked={form.tls}
                  className="mt-0.5 size-4 accent-indigo-600"
                  onChange={(event) => updateForm("tls", event.target.checked)}
                  type="checkbox"
                />
                <span>
                  <span className="block text-sm font-medium text-slate-800 dark:text-[#e9edef]">
                    TLS directo
                  </span>
                  <span className="mt-1 block text-xs text-slate-500 dark:text-[#aebac1]">
                    Actívalo cuando el servidor requiere SSL/TLS desde la conexión inicial.
                  </span>
                </span>
              </label>
              <label className="flex items-start gap-3 rounded-xl border border-slate-200 p-4 dark:border-[#374248]">
                <input
                  checked={form.mock}
                  className="mt-0.5 size-4 accent-indigo-600"
                  onChange={(event) => {
                    const mock = event.target.checked;
                    setForm((current) => ({
                      ...current,
                      mock,
                      verificationEnabled: false,
                    }));
                    setIsSaved(false);
                    setSmtpTested(false);
                    setTestMessage("");
                  }}
                  type="checkbox"
                />
                <span>
                  <span className="block text-sm font-medium text-slate-800 dark:text-[#e9edef]">
                    Modo de prueba (no envía correos)
                  </span>
                  <span className="mt-1 block text-xs text-slate-500 dark:text-[#aebac1]">
                    Úsalo solo para verificar el flujo sin conectar con el servidor SMTP.
                  </span>
                </span>
              </label>
              <label className="flex items-start gap-3 rounded-xl border border-indigo-100 bg-indigo-50/60 p-4 dark:border-indigo-900/70 dark:bg-[#18262d]">
                <input
                  checked={form.verificationEnabled}
                  className="mt-0.5 size-4 accent-indigo-600"
                  disabled={
                    form.mock ||
                    !smtpTested ||
                    (!testConfirmed && !form.verificationEnabled)
                  }
                  onChange={(event) =>
                    updateForm("verificationEnabled", event.target.checked)
                  }
                  type="checkbox"
                />
                <span>
                  <span className="flex items-center gap-2 text-sm font-semibold text-slate-900 dark:text-[#e9edef]">
                    <ShieldCheck aria-hidden="true" className="size-4 text-indigo-600 dark:text-indigo-300" />
                    Exigir verificación por correo en nuevos registros
                  </span>
                  <span className="mt-1 block text-xs leading-5 text-slate-600 dark:text-[#aebac1]">
                    El primer administrador siempre puede iniciar sesión sin
                    verificar. Al activar esto, los nuevos usuarios deberán
                    confirmar el correo.
                    {!smtpTested &&
                      " Guarda SMTP y envía un correo de prueba para habilitar esta opción."}
                    {smtpTested &&
                      !testConfirmed &&
                      !form.verificationEnabled &&
                      " Confirma primero que recibiste el correo de prueba."}
                  </span>
                </span>
              </label>
            </fieldset>

            <div className="flex justify-end border-t border-slate-100 pt-6 dark:border-[#26343b]">
              <button
                className="inline-flex h-11 items-center justify-center gap-2 rounded-xl bg-indigo-600 px-5 text-sm font-semibold text-white shadow-lg shadow-indigo-600/20 transition hover:bg-indigo-700 disabled:cursor-not-allowed disabled:opacity-60"
                disabled={isSaving || isTesting || isLoading}
                type="submit"
              >
                {isSaving ? (
                  <LoaderCircle aria-hidden="true" className="size-4 animate-spin" />
                ) : (
                  <Save aria-hidden="true" className="size-4" />
                )}
                Guardar configuración
              </button>
            </div>
          </form>
        ) : (
          <p
            className="mt-8 rounded-xl border border-rose-200 bg-rose-50 px-4 py-3 text-sm text-rose-700 dark:border-rose-900/70 dark:bg-rose-950/40 dark:text-rose-300"
            role="alert"
          >
            {errorMessage || "Solo un administrador puede configurar el correo."}
          </p>
        )}
      </section>

      {sendConsole && (
        <aside
          aria-label="Consola del envío SMTP"
          aria-live="assertive"
          className="w-full rounded-3xl border border-rose-200 bg-white p-5 shadow-sm dark:border-rose-900/70 dark:bg-[#111b21] xl:sticky xl:top-20"
        >
          <div className="flex items-start justify-between gap-3">
            <div className="flex items-start gap-3">
              <span className="flex size-10 shrink-0 items-center justify-center rounded-xl bg-rose-50 text-rose-600 dark:bg-rose-950/40 dark:text-rose-300">
                <CircleAlert aria-hidden="true" className="size-5" />
              </span>
              <div>
                <h2 className="text-sm font-semibold text-slate-950 dark:text-[#e9edef]">
                  Consola del envío
                </h2>
                <p className="mt-1 text-xs text-slate-500 dark:text-[#8696a0]">
                  Diagnóstico técnico SMTP
                </p>
              </div>
            </div>
            <span className="rounded-full bg-rose-50 px-2.5 py-1 text-[11px] font-semibold text-rose-700 dark:bg-rose-950/50 dark:text-rose-300">
              {sendConsole.status}
            </span>
          </div>

          <p className="mt-5 text-sm font-medium leading-5 text-rose-700 dark:text-rose-300">
            {sendConsole.message}
          </p>

          <div className="mt-4 overflow-hidden rounded-xl border border-slate-800 bg-slate-950">
            <div className="flex items-center justify-between border-b border-slate-800 px-3 py-2">
              <span className="flex items-center gap-2 text-xs font-medium text-slate-200">
                <Terminal aria-hidden="true" className="size-3.5 text-emerald-400" />
                smtp-test
              </span>
              <time className="text-[10px] text-slate-400">
                {sendConsole.timestamp}
              </time>
            </div>
            <pre className="max-h-[min(50vh,420px)] overflow-auto whitespace-pre-wrap break-words p-3 font-mono text-xs leading-5 text-emerald-200">
              {sendConsole.diagnostic}
            </pre>
          </div>

          <p className="mt-3 text-[11px] leading-5 text-slate-500 dark:text-[#8696a0]">
            Las credenciales y direcciones sensibles se ocultan del diagnóstico.
          </p>

          <button
            className="mt-4 inline-flex h-10 w-full items-center justify-center gap-2 rounded-xl border border-slate-200 text-sm font-semibold text-slate-700 transition hover:bg-slate-50 dark:border-[#374248] dark:text-[#d1d7db] dark:hover:bg-[#202c33]"
            onClick={() => void handleCopySendConsole()}
            type="button"
          >
            <Copy aria-hidden="true" className="size-4" />
            Copiar diagnóstico
          </button>

          <button
            className="mt-2 inline-flex h-10 w-full items-center justify-center gap-2 rounded-xl border border-slate-200 text-sm font-semibold text-slate-700 transition hover:bg-slate-50 disabled:cursor-not-allowed disabled:opacity-50 dark:border-[#374248] dark:text-[#d1d7db] dark:hover:bg-[#202c33]"
            disabled={!isSaved || form.mock || isSaving || isTesting}
            onClick={() => void handleTestEmail()}
            type="button"
          >
            {isTesting ? (
              <LoaderCircle aria-hidden="true" className="size-4 animate-spin" />
            ) : (
              <Send aria-hidden="true" className="size-4" />
            )}
            {isTesting ? "Enviando prueba…" : "Reintentar envío"}
          </button>
        </aside>
      )}
    </div>
  );
}
