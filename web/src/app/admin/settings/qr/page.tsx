"use client";

import { CheckCircle2, LoaderCircle, QrCode, Save } from "lucide-react";
import { sileo } from "sileo";
import { useEffect, useState, type FormEvent } from "react";

type QrSettings = {
  enabled: boolean;
  source: "database" | "environment";
  updatedAt: string | null;
};

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null;
}

function isQrSettings(value: unknown): value is QrSettings {
  return (
    isRecord(value) &&
    typeof value.enabled === "boolean" &&
    (value.source === "database" || value.source === "environment") &&
    (typeof value.updatedAt === "string" || value.updatedAt === null)
  );
}

function responseMessage(value: unknown, fallback: string) {
  return isRecord(value) && typeof value.message === "string"
    ? value.message
    : fallback;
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

export default function QrLoginSettingsPage() {
  const [settings, setSettings] = useState<QrSettings | null>(null);
  const [enabled, setEnabled] = useState(false);
  const [isLoading, setIsLoading] = useState(true);
  const [isSaving, setIsSaving] = useState(false);
  const [errorMessage, setErrorMessage] = useState("");

  useEffect(() => {
    let active = true;

    async function loadSettings() {
      try {
        const response = await fetch("/api/admin/qr-login", {
          cache: "no-store",
          signal: AbortSignal.timeout(15_000),
        });
        const result: unknown = await readJson(response);
        if (
          !response.ok ||
          !isRecord(result) ||
          !isQrSettings(result.settings)
        ) {
          throw new Error(
            responseMessage(result, "No se pudo cargar la configuración de QR."),
          );
        }
        if (active) {
          setSettings(result.settings);
          setEnabled(result.settings.enabled);
        }
      } catch (error) {
        if (active) {
          setErrorMessage(
            error instanceof Error
              ? error.message
              : "No se pudo cargar la configuración de QR.",
          );
        }
      } finally {
        if (active) setIsLoading(false);
      }
    }

    void loadSettings();
    return () => {
      active = false;
    };
  }, []);

  async function handleSave(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setIsSaving(true);
    setErrorMessage("");

    try {
      const response = await fetch("/api/admin/qr-login", {
        method: "PUT",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ enabled }),
        signal: AbortSignal.timeout(15_000),
      });
      const result: unknown = await readJson(response);
      if (
        !response.ok ||
        !isRecord(result) ||
        result.success !== true ||
        !isQrSettings(result.settings)
      ) {
        throw new Error(
          responseMessage(result, "No se pudo guardar la configuración de QR."),
        );
      }

      setSettings(result.settings);
      setEnabled(result.settings.enabled);
      sileo.success({ title: "Configuración de acceso QR guardada" });
    } catch (error) {
      const message =
        error instanceof Error
          ? error.message
          : "No se pudo guardar la configuración de QR.";
      setErrorMessage(message);
      sileo.error({ title: "Error al guardar", description: message });
    } finally {
      setIsSaving(false);
    }
  }

  return (
    <div className="p-4 sm:p-7 lg:p-10">
      <section className="mx-auto max-w-4xl rounded-3xl border border-slate-200/80 bg-white p-6 shadow-sm dark:border-[#26343b] dark:bg-[#111b21] sm:p-9">
        <div className="flex size-12 items-center justify-center rounded-2xl bg-indigo-50 text-indigo-600 dark:bg-indigo-950/50 dark:text-indigo-300">
          <QrCode aria-hidden="true" className="size-6" />
        </div>
        <h1 className="mt-6 text-2xl font-semibold tracking-tight text-slate-950 dark:text-[#e9edef]">
          Acceso con código QR
        </h1>
        <p className="mt-2 max-w-2xl text-sm leading-6 text-slate-600 dark:text-[#aebac1]">
          Controla si los usuarios pueden iniciar sesión en la web escaneando y
          aprobando un código desde la aplicación móvil de JChat.
        </p>

        {errorMessage && (
          <p
            className="mt-6 rounded-xl border border-rose-200 bg-rose-50 px-4 py-3 text-sm text-rose-700 dark:border-rose-900/70 dark:bg-rose-950/40 dark:text-rose-300"
            role="alert"
          >
            {errorMessage}
          </p>
        )}

        {isLoading ? (
          <div
            className="flex items-center gap-3 py-12 text-sm text-slate-500 dark:text-[#aebac1]"
            role="status"
          >
            <LoaderCircle aria-hidden="true" className="size-5 animate-spin" />
            Cargando configuración…
          </div>
        ) : (
          <form className="mt-8 space-y-6" onSubmit={handleSave}>
            <label className="flex cursor-pointer items-start gap-3 rounded-2xl border border-slate-200 p-4 dark:border-[#374248]">
              <input
                checked={enabled}
                className="mt-0.5 size-4 accent-indigo-600"
                onChange={(event) => setEnabled(event.target.checked)}
                type="checkbox"
              />
              <span>
                <span className="block text-sm font-semibold text-slate-900 dark:text-[#e9edef]">
                  Habilitar inicio de sesión por QR
                </span>
                <span className="mt-1 block text-xs leading-5 text-slate-500 dark:text-[#aebac1]">
                  Al desactivarlo, se oculta la opción QR y el backend rechaza
                  solicitudes QR nuevas y pendientes.
                </span>
              </span>
            </label>

            {settings?.source === "environment" && (
              <p className="rounded-xl border border-amber-200 bg-amber-50 px-4 py-3 text-sm text-amber-800 dark:border-amber-900/60 dark:bg-amber-950/30 dark:text-amber-200">
                El valor inicial proviene de la variable AUTH_QR_LOGIN_ENABLED.
                Al guardar, esta opción se administrará desde la base de datos.
              </p>
            )}

            <div className="flex flex-wrap items-center gap-4">
              <button
                className="inline-flex h-11 items-center gap-2 rounded-xl bg-indigo-600 px-5 text-sm font-semibold text-white transition hover:bg-indigo-700 disabled:cursor-not-allowed disabled:opacity-60"
                disabled={isSaving || (settings !== null && enabled === settings.enabled && settings.source === "database")}
                type="submit"
              >
                {isSaving ? (
                  <LoaderCircle aria-hidden="true" className="size-4 animate-spin" />
                ) : (
                  <Save aria-hidden="true" className="size-4" />
                )}
                {isSaving ? "Guardando…" : "Guardar"}
              </button>
              {settings?.updatedAt && (
                <span className="inline-flex items-center gap-1.5 text-xs text-emerald-700 dark:text-emerald-300">
                  <CheckCircle2 aria-hidden="true" className="size-4" />
                  Guardado: {new Date(settings.updatedAt).toLocaleString()}
                </span>
              )}
            </div>
          </form>
        )}
      </section>
    </div>
  );
}
