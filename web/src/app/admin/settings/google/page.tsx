"use client";

import {
  CheckCircle2,
  ExternalLink,
  Fingerprint,
  LoaderCircle,
  Save,
  ShieldCheck,
} from "lucide-react";
import { sileo } from "sileo";
import {
  useEffect,
  useState,
  useSyncExternalStore,
  type FormEvent,
} from "react";

type Settings = {
  clientId: string;
  enabled: boolean;
  clientSecretConfigured: boolean;
  source: "database" | "environment" | "unconfigured";
  updatedAt: string | null;
};

type SettingsForm = Pick<Settings, "clientId" | "enabled">;

const initialForm: SettingsForm = { clientId: "", enabled: false };
const subscribeToOrigin = () => () => {};
const getOriginSnapshot = () => window.location.origin;
const getOriginServerSnapshot = () => "";

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null;
}

function isSettings(value: unknown): value is Settings {
  return (
    isRecord(value) &&
    typeof value.clientId === "string" &&
    typeof value.enabled === "boolean" &&
    typeof value.clientSecretConfigured === "boolean" &&
    (value.source === "database" ||
      value.source === "environment" ||
      value.source === "unconfigured") &&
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

export default function GoogleOAuthSettingsPage() {
  const [form, setForm] = useState<SettingsForm>(initialForm);
  const [clientSecret, setClientSecret] = useState("");
  const [clientSecretConfigured, setClientSecretConfigured] = useState(false);
  const [source, setSource] = useState<Settings["source"]>("unconfigured");
  const [updatedAt, setUpdatedAt] = useState<string | null>(null);
  const origin = useSyncExternalStore(
    subscribeToOrigin,
    getOriginSnapshot,
    getOriginServerSnapshot,
  );
  const [isLoading, setIsLoading] = useState(true);
  const [isSaving, setIsSaving] = useState(false);
  const [isSaved, setIsSaved] = useState(false);
  const [errorMessage, setErrorMessage] = useState("");

  useEffect(() => {
    async function loadSettings() {
      try {
        const response = await fetch("/api/admin/google-oauth", {
          cache: "no-store",
          signal: AbortSignal.timeout(15_000),
        });
        const result: unknown = await readJson(response);
        if (!response.ok) {
          throw new Error(
            responseMessage(result, "No se pudo cargar la configuración de Google."),
          );
        }
        if (!isRecord(result) || !isSettings(result.settings)) {
          throw new Error("La respuesta de configuración no tiene un formato válido.");
        }

        const settings = result.settings;
        setForm({ clientId: settings.clientId, enabled: settings.enabled });
        setClientSecretConfigured(settings.clientSecretConfigured);
        setSource(settings.source);
        setUpdatedAt(settings.updatedAt);
        setIsSaved(true);
      } catch (error) {
        setErrorMessage(
          error instanceof Error
            ? error.message
            : "No se pudo cargar la configuración de Google.",
        );
      } finally {
        setIsLoading(false);
      }
    }

    void loadSettings();
  }, []);

  function updateForm<K extends keyof SettingsForm>(key: K, value: SettingsForm[K]) {
    setForm((current) => ({ ...current, [key]: value }));
    setIsSaved(false);
  }

  async function handleSave(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setIsSaving(true);
    setErrorMessage("");

    try {
      const response = await fetch("/api/admin/google-oauth", {
        method: "PUT",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ ...form, clientSecret }),
        signal: AbortSignal.timeout(15_000),
      });
      const result: unknown = await readJson(response);
      if (!response.ok || !isRecord(result) || result.success !== true) {
        throw new Error(
          responseMessage(result, "No se pudo guardar la configuración de Google."),
        );
      }
      if (!isSettings(result.settings)) {
        throw new Error("La respuesta guardada no tiene un formato válido.");
      }

      setClientSecret("");
      setClientSecretConfigured(result.settings.clientSecretConfigured);
      setSource(result.settings.source);
      setUpdatedAt(result.settings.updatedAt);
      setIsSaved(true);
      sileo.success({ title: "Configuración de Google guardada" });
    } catch (error) {
      const message =
        error instanceof Error
          ? error.message
          : "No se pudo guardar la configuración de Google.";
      setErrorMessage(message);
      sileo.error({ title: "Error al guardar", description: message });
    } finally {
      setIsSaving(false);
    }
  }

  const callbackUri = origin
    ? `${origin}/api/auth/google/callback`
    : "https://tu-dominio.com/api/auth/google/callback";

  return (
    <div className="p-4 sm:p-7 lg:p-10">
      <section className="mx-auto max-w-4xl space-y-6">
        <div className="rounded-3xl border border-slate-200/80 bg-white p-6 shadow-sm dark:border-[#26343b] dark:bg-[#111b21] sm:p-9">
          <div className="flex size-12 items-center justify-center rounded-2xl bg-indigo-50 text-indigo-600 dark:bg-indigo-950/50 dark:text-indigo-300">
            <Fingerprint aria-hidden="true" className="size-6" />
          </div>
          <h1 className="mt-6 text-2xl font-semibold tracking-tight text-slate-950 dark:text-[#e9edef]">
            Acceso con Google
          </h1>
          <p className="mt-2 max-w-2xl text-sm leading-6 text-slate-600 dark:text-[#aebac1]">
            Configura el cliente OAuth de tipo aplicación web. El Client Secret se cifra
            antes de guardarse y nunca se vuelve a mostrar.
          </p>

          {isLoading ? (
            <div className="flex items-center gap-3 py-12 text-sm text-slate-500 dark:text-[#aebac1]" role="status">
              <LoaderCircle aria-hidden="true" className="size-5 animate-spin text-current" />
              Cargando configuración…
            </div>
          ) : (
            <form className="mt-8 space-y-6" onSubmit={handleSave}>
              <div>
                <label
                  className="mb-2 block text-sm font-medium text-slate-700 dark:text-[#d1d7db]"
                  htmlFor="google-client-id"
                >
                  Client ID
                </label>
                <input
                  autoCapitalize="none"
                  autoComplete="off"
                  className="h-12 w-full rounded-xl border border-slate-200 bg-slate-50/70 px-4 text-sm text-slate-950 outline-none transition placeholder:text-slate-400 focus:border-indigo-400 focus:bg-white focus:ring-4 focus:ring-indigo-100 dark:border-[#374248] dark:bg-[#202c33] dark:text-[#e9edef] dark:placeholder:text-[#8696a0] dark:focus:bg-[#26343b] dark:focus:ring-indigo-900/50"
                  id="google-client-id"
                  name="clientId"
                  onChange={(event) => updateForm("clientId", event.target.value)}
                  placeholder="1234567890-abc.apps.googleusercontent.com"
                  spellCheck={false}
                  type="text"
                  value={form.clientId}
                />
              </div>

              <div>
                <label
                  className="mb-2 block text-sm font-medium text-slate-700 dark:text-[#d1d7db]"
                  htmlFor="google-client-secret"
                >
                  Client Secret
                </label>
                <input
                  autoComplete="new-password"
                  className="h-12 w-full rounded-xl border border-slate-200 bg-slate-50/70 px-4 text-sm text-slate-950 outline-none transition placeholder:text-slate-400 focus:border-indigo-400 focus:bg-white focus:ring-4 focus:ring-indigo-100 dark:border-[#374248] dark:bg-[#202c33] dark:text-[#e9edef] dark:placeholder:text-[#8696a0] dark:focus:bg-[#26343b] dark:focus:ring-indigo-900/50"
                  id="google-client-secret"
                  name="clientSecret"
                  onChange={(event) => {
                    setClientSecret(event.target.value);
                    setIsSaved(false);
                  }}
                  placeholder={
                    clientSecretConfigured
                      ? "Configurado; déjalo vacío para conservarlo"
                      : "Pega aquí el Client Secret"
                  }
                  type="password"
                  value={clientSecret}
                />
                <p className="mt-2 text-xs leading-5 text-slate-500 dark:text-[#aebac1]">
                  {source === "environment"
                    ? "Actualmente se obtiene de las variables del backend. Para guardarlo en el panel, ingresa el Client Secret."
                    : "Al guardar, el secreto nuevo reemplazará al actual. Si lo dejas vacío, se conserva el secreto guardado."}
                </p>
                <p className="mt-1 flex items-center gap-1.5 text-xs text-emerald-700 dark:text-emerald-300">
                  <ShieldCheck aria-hidden="true" className="size-4 text-current" />
                  {clientSecretConfigured
                    ? "Hay un Client Secret configurado; su valor está protegido."
                    : "Todavía no hay un Client Secret guardado."}
                </p>
              </div>

              <label className="flex cursor-pointer items-start gap-3 rounded-2xl border border-slate-200 p-4 dark:border-[#374248]">
                <input
                  checked={form.enabled}
                  className="mt-0.5 size-4 accent-indigo-600"
                  onChange={(event) => updateForm("enabled", event.target.checked)}
                  type="checkbox"
                />
                <span>
                  <span className="block text-sm font-semibold text-slate-900 dark:text-[#e9edef]">
                    Habilitar inicio de sesión con Google
                  </span>
                  <span className="mt-1 block text-xs leading-5 text-slate-500 dark:text-[#aebac1]">
                    Al desactivarlo, el botón de Google dejará de mostrarse en el inicio de
                    sesión y el backend rechazará nuevos intentos.
                  </span>
                </span>
              </label>

              {errorMessage && (
                <p
                  className="rounded-xl border border-rose-200 bg-rose-50 px-4 py-3 text-sm text-rose-700 dark:border-rose-900/70 dark:bg-rose-950/40 dark:text-rose-300"
                  role="alert"
                >
                  {errorMessage}
                </p>
              )}

              <div className="flex flex-wrap items-center gap-4">
                <button
                  className="inline-flex h-11 items-center gap-2 rounded-xl bg-indigo-600 px-5 text-sm font-semibold text-white transition hover:bg-indigo-700 disabled:cursor-not-allowed disabled:opacity-60"
                  disabled={isSaving || isSaved}
                  type="submit"
                >
                  {isSaving ? (
                    <LoaderCircle aria-hidden="true" className="size-4 animate-spin" />
                  ) : (
                    <Save aria-hidden="true" className="size-4" />
                  )}
                  {isSaving ? "Guardando…" : isSaved ? "Configuración guardada" : "Guardar"}
                </button>
                {isSaved && (
                  <span className="inline-flex items-center gap-1.5 text-xs text-emerald-700 dark:text-emerald-300">
                    <CheckCircle2 aria-hidden="true" className="size-4 text-current" />
                    {updatedAt
                      ? `Guardada: ${new Date(updatedAt).toLocaleString()}`
                      : source === "environment"
                        ? "Usando credenciales del backend"
                        : "Configuración cargada"}
                  </span>
                )}
              </div>
            </form>
          )}
        </div>

        <section className="rounded-3xl border border-slate-200/80 bg-white p-6 shadow-sm dark:border-[#26343b] dark:bg-[#111b21] sm:p-8">
          <h2 className="text-lg font-semibold text-slate-950 dark:text-[#e9edef]">
            Google Cloud Console
          </h2>
          <p className="mt-2 text-sm leading-6 text-slate-600 dark:text-[#aebac1]">
            En tu cliente OAuth de tipo <strong>Aplicación web</strong>, agrega estos valores.
            La URL de redirección usa el dominio actual del frontend.
          </p>
          <div className="mt-5 grid gap-4 sm:grid-cols-2">
            <div className="rounded-2xl bg-slate-50 p-4 dark:bg-[#202c33]">
              <p className="text-xs font-semibold uppercase tracking-wide text-slate-500 dark:text-[#aebac1]">
                Origen autorizado de JavaScript
              </p>
              <code className="mt-2 block break-all text-sm text-slate-900 dark:text-[#e9edef]">
                {origin || "https://tu-dominio.com"}
              </code>
            </div>
            <div className="rounded-2xl bg-slate-50 p-4 dark:bg-[#202c33]">
              <p className="text-xs font-semibold uppercase tracking-wide text-slate-500 dark:text-[#aebac1]">
                URI de redireccionamiento autorizada
              </p>
              <code className="mt-2 block break-all text-sm text-slate-900 dark:text-[#e9edef]">
                {callbackUri}
              </code>
            </div>
          </div>
          <p className="mt-4 text-sm leading-6 text-slate-600 dark:text-[#aebac1]">
            Repite ambos valores por cada dominio desde el que se usará JChat y asegúrate de
            que estén incluidos en <code className="rounded bg-slate-100 px-1 dark:bg-[#26343b] dark:text-[#e9edef]">AUTH_FRONTEND_ORIGIN</code>{" "}
            en el backend.
          </p>
          <a
            className="mt-4 inline-flex items-center gap-2 text-sm font-semibold text-indigo-600 hover:text-indigo-700 dark:text-indigo-300 dark:hover:text-indigo-200"
            href="https://console.cloud.google.com/apis/credentials"
            rel="noreferrer"
            target="_blank"
          >
            Abrir credenciales de Google Cloud
            <ExternalLink aria-hidden="true" className="size-4" />
          </a>
        </section>
      </section>
    </div>
  );
}
