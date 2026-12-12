"use client";

import {
  Archive,
  Download,
  FileUp,
  LoaderCircle,
  LockKeyhole,
} from "lucide-react";
import { useState, type FormEvent } from "react";

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null;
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

export default function ConfigurationBackupPage() {
  const [exportPassword, setExportPassword] = useState("");
  const [confirmPassword, setConfirmPassword] = useState("");
  const [includeSigningKey, setIncludeSigningKey] = useState(false);
  const [backupFile, setBackupFile] = useState<File | null>(null);
  const [importPassword, setImportPassword] = useState("");
  const [isExporting, setIsExporting] = useState(false);
  const [isImporting, setIsImporting] = useState(false);
  const [errorMessage, setErrorMessage] = useState("");
  const [successMessage, setSuccessMessage] = useState("");

  async function exportConfiguration(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setErrorMessage("");
    setSuccessMessage("");
    if (exportPassword.length < 12) {
      setErrorMessage("La contraseña del respaldo debe tener al menos 12 caracteres.");
      return;
    }
    if (exportPassword !== confirmPassword) {
      setErrorMessage("Las contraseñas no coinciden.");
      return;
    }

    setIsExporting(true);
    try {
      const response = await fetch("/api/admin/configuration-backup/export", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ password: exportPassword, includeSigningKey }),
        cache: "no-store",
        signal: AbortSignal.timeout(120_000),
      });
      if (!response.ok) {
        const result = await readJson(response);
        throw new Error(responseMessage(result, "No se pudo exportar la configuración."));
      }

      const archive = await response.blob();
      const objectUrl = URL.createObjectURL(archive);
      const link = document.createElement("a");
      link.href = objectUrl;
      link.download = "jchat-configuracion.jchatbackup";
      document.body.appendChild(link);
      link.click();
      link.remove();
      window.setTimeout(() => URL.revokeObjectURL(objectUrl), 1000);
      setSuccessMessage("Respaldo cifrado descargado. Guárdalo junto con su contraseña.");
    } catch (error) {
      setErrorMessage(
        error instanceof Error ? error.message : "No se pudo exportar la configuración.",
      );
    } finally {
      setIsExporting(false);
    }
  }

  async function importConfiguration(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setErrorMessage("");
    setSuccessMessage("");
    if (!backupFile) {
      setErrorMessage("Selecciona un archivo de respaldo.");
      return;
    }
    if (backupFile.size > 85 * 1024 * 1024) {
      setErrorMessage("El archivo de respaldo supera el límite de 85 MB.");
      return;
    }
    if (importPassword.length < 12) {
      setErrorMessage("Escribe la contraseña del respaldo (mínimo 12 caracteres).");
      return;
    }
    if (!window.confirm(
      "La importación reemplazará la configuración y las cuentas actuales. "
        + "Solo se permite en una instalación nueva con la cuenta del administrador. ¿Continuar?",
    )) {
      return;
    }

    setIsImporting(true);
    try {
      const archive: unknown = JSON.parse(await backupFile.text());
      const response = await fetch("/api/admin/configuration-backup/import", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ archive, password: importPassword }),
        cache: "no-store",
        signal: AbortSignal.timeout(120_000),
      });
      const result: unknown = await readJson(response);
      if (
        !response.ok ||
        !isRecord(result) ||
        result.success !== true ||
        typeof result.message !== "string"
      ) {
        throw new Error(responseMessage(result, "No se pudo importar la configuración."));
      }

      const importedUsers =
        typeof result.importedUsers === "number" ? result.importedUsers : 0;
      const linked = result.administratorLinked === true
        ? "Se vinculó la cuenta administradora por correo."
        : "Se conservó la cuenta administradora de esta instalación.";
      const keyRestored = result.signingKeyRestored === true
        ? " Se restauró también la clave privada de federación."
        : "";
      const renamedUsernames =
        typeof result.renamedUsernames === "number" ? result.renamedUsernames : 0;
      const renamedMessage = renamedUsernames > 0
        ? ` ${renamedUsernames} nombre(s) de usuario se ajustaron para evitar duplicados.`
        : "";
      setSuccessMessage(
        `${result.message} ${importedUsers} ${importedUsers === 1 ? "cuenta importada" : "cuentas importadas"}. ${linked}${keyRestored}${renamedMessage}`,
      );
    } catch (error) {
      const message =
        error instanceof SyntaxError
          ? "El archivo seleccionado no contiene un respaldo JSON válido."
          : error instanceof Error
            ? error.message
            : "No se pudo importar la configuración.";
      setErrorMessage(message);
    } finally {
      setIsImporting(false);
    }
  }

  return (
    <div className="p-4 sm:p-7 lg:p-10">
      <section className="mx-auto max-w-5xl">
        <div className="mb-7 flex items-center gap-4">
          <div className="flex size-12 shrink-0 items-center justify-center rounded-2xl bg-indigo-50 text-indigo-600 dark:bg-indigo-950/50 dark:text-indigo-300">
            <Archive aria-hidden="true" className="size-6" />
          </div>
          <div>
            <h1 className="text-2xl font-semibold tracking-tight text-slate-950 dark:text-[#e9edef]">
              Respaldo de configuración
            </h1>
            <p className="mt-1 text-sm text-slate-600 dark:text-[#aebac1]">
              Exporta o restaura los ajustes administrativos de JChat.
            </p>
          </div>
        </div>

        {(errorMessage || successMessage) && (
          <p
            className={`mb-6 rounded-xl border px-4 py-3 text-sm ${
              errorMessage
                ? "border-rose-200 bg-rose-50 text-rose-700 dark:border-rose-900/70 dark:bg-rose-950/40 dark:text-rose-300"
                : "border-emerald-200 bg-emerald-50 text-emerald-800 dark:border-emerald-900/70 dark:bg-emerald-950/30 dark:text-emerald-300"
            }`}
            role={errorMessage ? "alert" : "status"}
          >
            {errorMessage || successMessage}
          </p>
        )}

        <div className="grid gap-6 lg:grid-cols-2">
          <section className="rounded-3xl border border-slate-200/80 bg-white p-6 shadow-sm dark:border-[#26343b] dark:bg-[#111b21] sm:p-8">
            <div className="flex items-center gap-3">
              <Download aria-hidden="true" className="size-5 text-indigo-600 dark:text-[#00a884]" />
              <h2 className="text-lg font-semibold text-slate-950 dark:text-[#e9edef]">
                Exportar respaldo
              </h2>
            </div>
            <p className="mt-3 text-sm leading-6 text-slate-600 dark:text-[#aebac1]">
              Incluye usuarios y roles, SMTP, Google, QR, perfil del servidor y
              alianzas federadas. Las credenciales y hashes se guardan dentro
              de un archivo cifrado con AES-GCM. No incluye sesiones,
              conversaciones ni identidades o claves de dispositivos móviles.
            </p>

            <form className="mt-6 space-y-4" onSubmit={exportConfiguration}>
              <label className="block text-sm font-medium text-slate-700 dark:text-[#d1d7da]">
                Contraseña del respaldo
                <input
                  autoComplete="new-password"
                  className="mt-2 h-11 w-full rounded-xl border border-slate-300 bg-white px-3 text-sm text-slate-950 outline-none focus:border-indigo-500 focus:ring-2 focus:ring-indigo-500/20 dark:border-[#374248] dark:bg-[#202c33] dark:text-[#e9edef]"
                  maxLength={1024}
                  minLength={12}
                  onChange={(event) => setExportPassword(event.target.value)}
                  required
                  type="password"
                  value={exportPassword}
                />
              </label>
              <label className="block text-sm font-medium text-slate-700 dark:text-[#d1d7da]">
                Repite la contraseña
                <input
                  autoComplete="new-password"
                  className="mt-2 h-11 w-full rounded-xl border border-slate-300 bg-white px-3 text-sm text-slate-950 outline-none focus:border-indigo-500 focus:ring-2 focus:ring-indigo-500/20 dark:border-[#374248] dark:bg-[#202c33] dark:text-[#e9edef]"
                  maxLength={1024}
                  minLength={12}
                  onChange={(event) => setConfirmPassword(event.target.value)}
                  required
                  type="password"
                  value={confirmPassword}
                />
              </label>
              <label className="flex cursor-pointer items-start gap-3 rounded-xl border border-slate-200 p-3 dark:border-[#374248]">
                <input
                  checked={includeSigningKey}
                  className="mt-0.5 size-4 accent-indigo-600"
                  onChange={(event) => setIncludeSigningKey(event.target.checked)}
                  type="checkbox"
                />
                <span className="text-sm text-slate-700 dark:text-[#d1d7da]">
                  Incluir la clave privada de federación
                  <span className="mt-1 block text-xs leading-5 text-slate-500 dark:text-[#aebac1]">
                    Es opcional. Si no la incluyes, conserva por separado el
                    archivo configurado en el servidor actual. Para restaurarla,
                    configura también FEDERATION_SIGNING_PRIVATE_KEY_PATH en el
                    servidor nuevo.
                  </span>
                </span>
              </label>
              <button
                className="inline-flex h-11 w-full items-center justify-center gap-2 rounded-xl bg-indigo-600 px-5 text-sm font-semibold text-white transition hover:bg-indigo-700 disabled:cursor-not-allowed disabled:opacity-60"
                disabled={isExporting}
                type="submit"
              >
                {isExporting ? (
                  <LoaderCircle aria-hidden="true" className="size-4 animate-spin" />
                ) : (
                  <LockKeyhole aria-hidden="true" className="size-4" />
                )}
                {isExporting ? "Cifrando y exportando…" : "Exportar archivo cifrado"}
              </button>
            </form>
          </section>

          <section className="rounded-3xl border border-slate-200/80 bg-white p-6 shadow-sm dark:border-[#26343b] dark:bg-[#111b21] sm:p-8">
            <div className="flex items-center gap-3">
              <FileUp aria-hidden="true" className="size-5 text-indigo-600 dark:text-[#00a884]" />
              <h2 className="text-lg font-semibold text-slate-950 dark:text-[#e9edef]">
                Importar respaldo
              </h2>
            </div>
            <p className="mt-3 text-sm leading-6 text-slate-600 dark:text-[#aebac1]">
              Primero crea la base de datos nueva y registra la cuenta que
              importará el respaldo. Si su correo coincide, se vinculará esa
              cuenta y conservará el rol de administrador.
            </p>

            <form className="mt-6 space-y-4" onSubmit={importConfiguration}>
              <label className="block text-sm font-medium text-slate-700 dark:text-[#d1d7da]">
                Archivo de respaldo
                <input
                  accept=".jchatbackup,.json,application/json"
                  className="mt-2 block w-full cursor-pointer rounded-xl border border-slate-300 bg-white px-3 py-2.5 text-sm text-slate-600 file:mr-3 file:rounded-lg file:border-0 file:bg-slate-100 file:px-3 file:py-1.5 file:text-sm file:font-medium file:text-slate-700 dark:border-[#374248] dark:bg-[#202c33] dark:text-[#aebac1] dark:file:bg-[#374248] dark:file:text-[#e9edef]"
                  onChange={(event) => setBackupFile(event.target.files?.[0] ?? null)}
                  required
                  type="file"
                />
              </label>
              <label className="block text-sm font-medium text-slate-700 dark:text-[#d1d7da]">
                Contraseña del respaldo
                <input
                  autoComplete="current-password"
                  className="mt-2 h-11 w-full rounded-xl border border-slate-300 bg-white px-3 text-sm text-slate-950 outline-none focus:border-indigo-500 focus:ring-2 focus:ring-indigo-500/20 dark:border-[#374248] dark:bg-[#202c33] dark:text-[#e9edef]"
                  maxLength={1024}
                  minLength={12}
                  onChange={(event) => setImportPassword(event.target.value)}
                  required
                  type="password"
                  value={importPassword}
                />
              </label>
              <p className="rounded-xl border border-amber-200 bg-amber-50 px-3 py-2.5 text-xs leading-5 text-amber-800 dark:border-amber-900/60 dark:bg-amber-950/30 dark:text-amber-200">
                Por seguridad, la importación solo se permite cuando la base
                contiene únicamente la cuenta administradora y no tiene
                servidores federados configurados.
              </p>
              <button
                className="inline-flex h-11 w-full items-center justify-center gap-2 rounded-xl bg-slate-900 px-5 text-sm font-semibold text-white transition hover:bg-slate-800 disabled:cursor-not-allowed disabled:opacity-60 dark:bg-[#00a884] dark:text-slate-950 dark:hover:bg-[#06cf9c]"
                disabled={isImporting}
                type="submit"
              >
                {isImporting ? (
                  <LoaderCircle aria-hidden="true" className="size-4 animate-spin" />
                ) : (
                  <FileUp aria-hidden="true" className="size-4" />
                )}
                {isImporting ? "Validando e importando…" : "Importar configuración"}
              </button>
            </form>
          </section>
        </div>
      </section>
    </div>
  );
}
