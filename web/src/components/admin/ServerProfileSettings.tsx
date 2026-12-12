"use client";

import {
  CheckCircle2,
  ImageUp,
  LoaderCircle,
  Save,
  Server,
  ShieldCheck,
} from "lucide-react";
import Image from "next/image";
import { sileo } from "sileo";
import { useEffect, useState, type ChangeEvent, type FormEvent } from "react";

type ServerProfile = {
  origin: string;
  title: string | null;
  description: string | null;
  imageUrl: string | null;
  publishTitle: boolean;
  publishDescription: boolean;
  publishImage: boolean;
  publishUserCount: boolean;
  updatedAt: string | null;
};

const emptyProfile: ServerProfile = {
  origin: "",
  title: "",
  description: "",
  imageUrl: "",
  publishTitle: false,
  publishDescription: false,
  publishImage: false,
  publishUserCount: false,
  updatedAt: null,
};

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null;
}

function isServerProfile(value: unknown): value is ServerProfile {
  return (
    isRecord(value) &&
    typeof value.origin === "string" &&
    (typeof value.title === "string" || value.title === null) &&
    (typeof value.description === "string" || value.description === null) &&
    (typeof value.imageUrl === "string" || value.imageUrl === null) &&
    typeof value.publishTitle === "boolean" &&
    typeof value.publishDescription === "boolean" &&
    typeof value.publishImage === "boolean" &&
    typeof value.publishUserCount === "boolean" &&
    (typeof value.updatedAt === "string" || value.updatedAt === null)
  );
}

type BackendResponse = {
  body: unknown;
  text: string;
};

async function readBackendResponse(response: Response): Promise<BackendResponse> {
  const text = await response.text();
  if (!text.trim()) return { body: null, text };
  try {
    return { body: JSON.parse(text) as unknown, text };
  } catch (error) {
    if (error instanceof SyntaxError) return { body: text, text };
    throw error;
  }
}

function responseMessage(result: BackendResponse, response: Response) {
  if (isRecord(result.body)) {
    if (typeof result.body.message === "string") return result.body.message;
    if (typeof result.body.error === "string") return result.body.error;
  }
  if (typeof result.body === "string" && result.body.trim()) return result.body;
  if (result.text.trim()) return result.text;
  return response.statusText || String(response.status);
}

export function ServerProfileSettings() {
  const [profile, setProfile] = useState<ServerProfile>(emptyProfile);
  const [isLoading, setIsLoading] = useState(true);
  const [isSaving, setIsSaving] = useState(false);
  const [isUploadingImage, setIsUploadingImage] = useState(false);
  const [errorMessage, setErrorMessage] = useState("");

  useEffect(() => {
    let active = true;

    async function loadProfile() {
      try {
        const response = await fetch("/api/admin/federation/profile", {
          cache: "no-store",
          signal: AbortSignal.timeout(15_000),
        });
        const result = await readBackendResponse(response);
        if (!response.ok || !isRecord(result.body) || !isServerProfile(result.body.profile)) {
          throw new Error(responseMessage(result, response));
        }
        if (active) setProfile(result.body.profile);
      } catch (error) {
        if (active) {
          setErrorMessage(error instanceof Error ? error.message : String(error));
        }
      } finally {
        if (active) setIsLoading(false);
      }
    }

    void loadProfile();
    return () => {
      active = false;
    };
  }, []);

  async function saveProfile(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setIsSaving(true);
    setErrorMessage("");
    try {
      const response = await fetch("/api/admin/federation/profile", {
        method: "PUT",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          title: profile.title,
          description: profile.description,
          publishTitle: profile.publishTitle,
          publishDescription: profile.publishDescription,
          publishImage: profile.publishImage,
          publishUserCount: profile.publishUserCount,
        }),
        signal: AbortSignal.timeout(15_000),
      });
      const result = await readBackendResponse(response);
      if (!response.ok || !isRecord(result.body) || result.body.success !== true ||
          !isServerProfile(result.body.profile)) {
        throw new Error(responseMessage(result, response));
      }
      setProfile(result.body.profile);
      sileo.success({ title: "Perfil del servidor guardado" });
    } catch (error) {
      const message = error instanceof Error ? error.message : String(error);
      setErrorMessage(message);
      sileo.error({ title: "Error al guardar", description: message });
    } finally {
      setIsSaving(false);
    }
  }

  function update<K extends keyof ServerProfile>(key: K, value: ServerProfile[K]) {
    setProfile((current) => ({ ...current, [key]: value }));
  }

  async function uploadImage(event: ChangeEvent<HTMLInputElement>) {
    const file = event.target.files?.[0];
    event.target.value = "";
    if (!file) return;
    if (file.type !== "image/png" && file.type !== "image/jpeg") {
      setErrorMessage("Selecciona una imagen PNG o JPEG.");
      return;
    }
    if (file.size > 2 * 1024 * 1024) {
      setErrorMessage("La imagen no puede superar 2 MB.");
      return;
    }

    setIsUploadingImage(true);
    setErrorMessage("");
    try {
      const bytes = new Uint8Array(await file.arrayBuffer());
      let binary = "";
      for (let offset = 0; offset < bytes.length; offset += 0x8000) {
        binary += String.fromCharCode(...bytes.subarray(offset, offset + 0x8000));
      }
      const response = await fetch("/api/admin/federation/profile/image", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ dataUrl: `data:${file.type};base64,${btoa(binary)}` }),
        signal: AbortSignal.timeout(30_000),
      });
      const result = await readBackendResponse(response);
      if (!response.ok || !isRecord(result.body) || result.body.success !== true ||
          !isServerProfile(result.body.profile)) {
        throw new Error(responseMessage(result, response));
      }
      setProfile(result.body.profile);
      sileo.success({ title: "Imagen del servidor cargada" });
    } catch (error) {
      const message = error instanceof Error ? error.message : String(error);
      setErrorMessage(message);
      sileo.error({ title: "Error al subir imagen", description: message });
    } finally {
      setIsUploadingImage(false);
    }
  }

  return (
    <div className="p-4 sm:p-7 lg:p-10">
      <section className="mx-auto max-w-4xl rounded-3xl border border-slate-200/80 bg-white p-6 shadow-sm dark:border-[#26343b] dark:bg-[#111b21] sm:p-9">
        <div className="flex size-12 items-center justify-center rounded-2xl bg-indigo-50 text-indigo-600 dark:bg-indigo-950/50 dark:text-indigo-300">
          <Server aria-hidden="true" className="size-6" />
        </div>
        <h1 className="mt-6 text-2xl font-semibold tracking-tight text-slate-950 dark:text-[#e9edef]">
          Perfil del servidor
        </h1>
        <p className="mt-2 max-w-2xl text-sm leading-6 text-slate-600 dark:text-[#aebac1]">
          Decide qué información verá otro administrador al consultar este servidor
          antes de enviar una solicitud de alianza. Si no publicas campos, solo se
          confirma que es una instancia de JChat.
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
          <div className="flex items-center gap-3 py-12 text-sm text-slate-500 dark:text-[#aebac1]" role="status">
            <LoaderCircle aria-hidden="true" className="size-5 animate-spin" />
            Cargando perfil…
          </div>
        ) : (
          <form className="mt-8 space-y-6" onSubmit={saveProfile}>
            <div className="grid gap-5">
              <label className="block space-y-2">
                <span className="text-sm font-semibold text-slate-900 dark:text-[#e9edef]">
                  Título
                </span>
                <input
                  className="h-11 w-full rounded-xl border border-slate-200 bg-white px-3 text-sm dark:border-[#374248] dark:bg-[#202c33] dark:text-[#e9edef]"
                  maxLength={120}
                  onChange={(event) => update("title", event.target.value)}
                  placeholder="Ej. Comunidad JChat"
                  value={profile.title ?? ""}
                />
              </label>
              <label className="block space-y-2">
                <span className="text-sm font-semibold text-slate-900 dark:text-[#e9edef]">
                  Descripción
                </span>
                <textarea
                  className="min-h-28 w-full rounded-xl border border-slate-200 bg-white px-3 py-2 text-sm dark:border-[#374248] dark:bg-[#202c33] dark:text-[#e9edef]"
                  maxLength={1000}
                  onChange={(event) => update("description", event.target.value)}
                  placeholder="Describe brevemente este servidor."
                  value={profile.description ?? ""}
                />
              </label>
              <div className="space-y-3">
                <span className="block text-sm font-semibold text-slate-900 dark:text-[#e9edef]">
                  Imagen del servidor
                </span>
                <div className="flex flex-wrap items-center gap-4">
                  {profile.imageUrl ? (
                    <Image
                      alt="Imagen actual del servidor"
                      className="size-20 rounded-2xl border border-slate-200 object-cover dark:border-[#374248]"
                      height={80}
                      src={profile.imageUrl}
                      unoptimized
                      width={80}
                    />
                  ) : (
                    <div className="flex size-20 items-center justify-center rounded-2xl border border-dashed border-slate-300 text-slate-400 dark:border-[#374248] dark:text-[#8696a0]">
                      <Server aria-hidden="true" className="size-7" />
                    </div>
                  )}
                  <label className="inline-flex h-10 cursor-pointer items-center gap-2 rounded-xl border border-slate-200 px-4 text-sm font-semibold text-slate-700 transition hover:bg-slate-50 dark:border-[#374248] dark:text-[#e9edef] dark:hover:bg-[#202c33]">
                    {isUploadingImage ? (
                      <LoaderCircle aria-hidden="true" className="size-4 animate-spin" />
                    ) : (
                      <ImageUp aria-hidden="true" className="size-4" />
                    )}
                    {isUploadingImage ? "Subiendo…" : "Subir imagen PNG o JPEG"}
                    <input
                      accept="image/png,image/jpeg"
                      className="sr-only"
                      disabled={isUploadingImage || isSaving}
                      onChange={(event) => void uploadImage(event)}
                      type="file"
                    />
                  </label>
                </div>
                <p className="text-xs text-slate-500 dark:text-[#8696a0]">
                  Máximo 2 MB y 4 megapíxeles. Se guarda como PNG en el servidor.
                </p>
              </div>
            </div>

            <fieldset className="space-y-3">
              <legend className="text-sm font-semibold text-slate-900 dark:text-[#e9edef]">
                Información que pueden ver otros servidores
              </legend>
              {([
                ["publishTitle", "Publicar el título"],
                ["publishDescription", "Publicar la descripción"],
                ["publishImage", "Publicar la imagen"],
                ["publishUserCount", "Publicar la cantidad de usuarios registrados"],
              ] as const).map(([field, label]) => (
                <label
                  className="flex cursor-pointer items-start gap-3 rounded-xl border border-slate-200 p-3 dark:border-[#374248]"
                  key={field}
                >
                  <input
                    checked={profile[field]}
                    className="mt-0.5 size-4 accent-indigo-600"
                    onChange={(event) => update(field, event.target.checked)}
                    type="checkbox"
                  />
                  <span className="text-sm text-slate-700 dark:text-[#aebac1]">{label}</span>
                </label>
              ))}
            </fieldset>

            <p className="flex gap-2 rounded-xl border border-indigo-100 bg-indigo-50 px-4 py-3 text-sm leading-5 text-indigo-800 dark:border-indigo-900/60 dark:bg-indigo-950/30 dark:text-indigo-200">
              <ShieldCheck aria-hidden="true" className="mt-0.5 size-4 shrink-0" />
              Si desactivas todas las opciones, los demás solo recibirán la identidad
              técnica necesaria para comprobar que responde un servidor JChat.
            </p>

            <div className="flex flex-wrap items-center gap-4">
              <button
                className="inline-flex h-11 items-center gap-2 rounded-xl bg-indigo-600 px-5 text-sm font-semibold text-white transition hover:bg-indigo-700 disabled:cursor-not-allowed disabled:opacity-60"
                disabled={isSaving}
                type="submit"
              >
                {isSaving ? (
                  <LoaderCircle aria-hidden="true" className="size-4 animate-spin" />
                ) : (
                  <Save aria-hidden="true" className="size-4" />
                )}
                {isSaving ? "Guardando…" : "Guardar perfil"}
              </button>
              {profile.updatedAt && (
                <span className="inline-flex items-center gap-1.5 text-xs text-emerald-700 dark:text-emerald-300">
                  <CheckCircle2 aria-hidden="true" className="size-4" />
                  Guardado: {new Date(profile.updatedAt).toLocaleString()}
                </span>
              )}
            </div>
          </form>
        )}
      </section>
    </div>
  );
}
