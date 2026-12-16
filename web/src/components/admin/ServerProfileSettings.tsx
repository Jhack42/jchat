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
import {
  useEffect,
  useState,
  type ChangeEvent,
  type DragEvent,
  type FormEvent,
} from "react";

type ServerProfile = {
  serverId: string;
  federationEnabled: boolean;
  signingKeyId: string | null;
  realtimeKeys: {
    state:
      | "MISSING"
      | "VALID"
      | "PRIVATE_ONLY"
      | "PUBLIC_ONLY"
      | "MISMATCH"
      | "INVALID_PRIVATE"
      | "INVALID_PUBLIC"
      | "INVALID_PAIR"
      | "ACCESS_ERROR"
      | "CONFIGURATION_ERROR";
    configured: boolean;
    generationAllowed: boolean;
    restartRequired: boolean;
    keyId: string;
    message: string;
  };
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
  serverId: "",
  federationEnabled: false,
  signingKeyId: null,
  realtimeKeys: {
    state: "MISSING",
    configured: false,
    generationAllowed: true,
    restartRequired: false,
    keyId: "",
    message: "",
  },
  title: "",
  description: "",
  imageUrl: "",
  publishTitle: false,
  publishDescription: false,
  publishImage: false,
  publishUserCount: false,
  updatedAt: null,
};

const MAX_IMAGE_BYTES = 2 * 1024 * 1024;
const MAX_IMAGE_PIXELS = 4_194_304;
const SERVER_IMAGE_TYPES = new Set([
  "image/png",
  "image/jpeg",
  "image/jpg",
  "image/gif",
  "image/bmp",
  "image/x-ms-bmp",
  "image/tiff",
  "image/tif",
]);
const BROWSER_CONVERTED_IMAGE_TYPES = new Set(["image/webp", "image/avif"]);
const IMAGE_TYPES_BY_EXTENSION: Record<string, string> = {
  avif: "image/avif",
  bmp: "image/bmp",
  gif: "image/gif",
  jpeg: "image/jpeg",
  jpg: "image/jpeg",
  png: "image/png",
  tif: "image/tiff",
  tiff: "image/tiff",
  webp: "image/webp",
};

function getImageMimeType(file: File) {
  const declaredType = file.type.toLowerCase();
  if (declaredType) return declaredType === "image/jpg" ? "image/jpeg" : declaredType;
  const extension = file.name.toLowerCase().split(".").pop() ?? "";
  return IMAGE_TYPES_BY_EXTENSION[extension] ?? "";
}

function encodeImageDataUrl(bytes: Uint8Array, mimeType: string) {
  let binary = "";
  for (let offset = 0; offset < bytes.length; offset += 0x8000) {
    binary += String.fromCharCode(...bytes.subarray(offset, offset + 0x8000));
  }
  return `data:${mimeType};base64,${btoa(binary)}`;
}

async function createImageDataUrl(file: File, mimeType: string) {
  if (!BROWSER_CONVERTED_IMAGE_TYPES.has(mimeType)) {
    return encodeImageDataUrl(new Uint8Array(await file.arrayBuffer()), mimeType);
  }
  if (typeof createImageBitmap !== "function") {
    throw new Error("Tu navegador no puede convertir este formato. Usa PNG o JPEG.");
  }

  const bitmap = await createImageBitmap(file);
  try {
    if (bitmap.width * bitmap.height > MAX_IMAGE_PIXELS) {
      throw new Error("La imagen no puede superar 4 megapíxeles.");
    }

    const canvas = document.createElement("canvas");
    canvas.width = bitmap.width;
    canvas.height = bitmap.height;
    const context = canvas.getContext("2d");
    if (!context) throw new Error("No se pudo preparar la imagen para convertirla.");
    context.drawImage(bitmap, 0, 0);

    const png = await new Promise<Blob>((resolve, reject) => {
      canvas.toBlob((blob) => {
        if (blob) resolve(blob);
        else reject(new Error("No se pudo convertir la imagen a PNG."));
      }, "image/png");
    });
    if (png.size > MAX_IMAGE_BYTES) {
      throw new Error("La imagen convertida supera el límite de 2 MB.");
    }
    return encodeImageDataUrl(new Uint8Array(await png.arrayBuffer()), "image/png");
  } finally {
    bitmap.close();
  }
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null;
}

function isServerProfile(value: unknown): value is ServerProfile {
  return (
    isRecord(value) &&
    typeof value.serverId === "string" &&
    typeof value.federationEnabled === "boolean" &&
    (typeof value.signingKeyId === "string" || value.signingKeyId === null) &&
    isRecord(value.realtimeKeys) &&
    typeof value.realtimeKeys.state === "string" &&
    typeof value.realtimeKeys.configured === "boolean" &&
    typeof value.realtimeKeys.generationAllowed === "boolean" &&
    typeof value.realtimeKeys.restartRequired === "boolean" &&
    typeof value.realtimeKeys.keyId === "string" &&
    typeof value.realtimeKeys.message === "string" &&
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
  const [isDraggingImage, setIsDraggingImage] = useState(false);
  const [isSettingUpIdentity, setIsSettingUpIdentity] = useState(false);
  const [isGeneratingRealtimeKeys, setIsGeneratingRealtimeKeys] = useState(false);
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
        if (active) {
          setProfile(result.body.profile);
        }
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

  async function setupIdentity() {
    const identityAlreadyEnabled = profile.federationEnabled;
    setIsSettingUpIdentity(true);
    setErrorMessage("");
    try {
      const response = await fetch("/api/admin/federation/profile/identity", {
        method: "POST",
        signal: AbortSignal.timeout(30_000),
      });
      const result = await readBackendResponse(response);
      if (!response.ok || !isRecord(result.body) || result.body.success !== true ||
          !isServerProfile(result.body.profile)) {
        throw new Error(responseMessage(result, response));
      }
      setProfile(result.body.profile);
      sileo.success({
        title: identityAlreadyEnabled
          ? "Firma verificada"
          : "Identidad de firma del servidor configurada",
      });
    } catch (error) {
      const message = error instanceof Error ? error.message : String(error);
      setErrorMessage(message);
      sileo.error({ title: "No se pudo configurar la firma", description: message });
    } finally {
      setIsSettingUpIdentity(false);
    }
  }

  async function generateRealtimeKeys() {
    setIsGeneratingRealtimeKeys(true);
    setErrorMessage("");
    try {
      const response = await fetch("/api/admin/federation/profile/realtime-keys", {
        method: "POST",
        signal: AbortSignal.timeout(30_000),
      });
      const result = await readBackendResponse(response);
      if (!response.ok || !isRecord(result.body) || result.body.success !== true ||
          !isServerProfile(result.body.profile)) {
        throw new Error(responseMessage(result, response));
      }
      setProfile(result.body.profile);
      sileo.success({
        title: "Claves de Realtime generadas",
        description: "Es necesario reiniciar Quarkus y Realtime Gateway (Rust) "
          + "para que ambos servicios carguen las nuevas claves.",
      });
    } catch (error) {
      const message = error instanceof Error ? error.message : String(error);
      setErrorMessage(message);
      sileo.error({ title: "No se pudieron generar las claves", description: message });
    } finally {
      setIsGeneratingRealtimeKeys(false);
    }
  }

  function update<K extends keyof ServerProfile>(key: K, value: ServerProfile[K]) {
    setProfile((current) => ({ ...current, [key]: value }));
  }

  async function uploadImageFile(file: File | undefined) {
    if (!file || isUploadingImage || isSaving) return;
    const mimeType = getImageMimeType(file);
    if (!SERVER_IMAGE_TYPES.has(mimeType) && !BROWSER_CONVERTED_IMAGE_TYPES.has(mimeType)) {
      setErrorMessage("Formatos admitidos: PNG, JPEG, GIF, BMP, TIFF, WebP y AVIF.");
      return;
    }
    if (file.size > MAX_IMAGE_BYTES) {
      setErrorMessage("La imagen no puede superar 2 MB.");
      return;
    }

    setIsUploadingImage(true);
    setErrorMessage("");
    try {
      const dataUrl = await createImageDataUrl(file, mimeType);
      const response = await fetch("/api/admin/federation/profile/image", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ dataUrl }),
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

  function uploadImage(event: ChangeEvent<HTMLInputElement>) {
    const file = event.target.files?.[0];
    event.target.value = "";
    void uploadImageFile(file);
  }

  function handleImageDrop(event: DragEvent<HTMLDivElement>) {
    event.preventDefault();
    setIsDraggingImage(false);
    void uploadImageFile(event.dataTransfer.files[0]);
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
            <section className="space-y-4 rounded-2xl border border-indigo-100 bg-indigo-50/60 p-5 dark:border-indigo-900/50 dark:bg-indigo-950/20">
              <div>
                <h2 className="text-base font-semibold text-slate-900 dark:text-[#e9edef]">
                  Identidad y firma del servidor
                </h2>
                <p className="mt-1 text-sm leading-5 text-slate-600 dark:text-[#aebac1]">
                  La identidad criptográfica es el DNI de esta instancia: no cambia
                  al cambiar el nombre del perfil. La clave privada se guarda en
                  este servidor, no en la base de datos. Los dominios y puertos
                  son rutas de acceso: no cambian ni definen esta identidad.
                </p>
              </div>
              {profile.serverId && (
                <div className="space-y-1 text-xs text-slate-600 dark:text-[#aebac1]">
                  <p className="break-all">
                    <span className="font-semibold">ID estable:</span> {profile.serverId}
                  </p>
                  {profile.signingKeyId && (
                    <p className="break-all">
                      <span className="font-semibold">Clave activa:</span> {profile.signingKeyId}
                    </p>
                  )}
                  <p>
                    Estado: {profile.federationEnabled ? "Federación habilitada" : "Federación deshabilitada"}
                  </p>
                </div>
              )}
              <button
                className="inline-flex h-11 items-center gap-2 rounded-xl bg-indigo-600 px-5 text-sm font-semibold text-white transition hover:bg-indigo-700 disabled:cursor-not-allowed disabled:opacity-60"
                disabled={isSettingUpIdentity || isSaving || isUploadingImage}
                onClick={() => void setupIdentity()}
                type="button"
              >
                {isSettingUpIdentity ? (
                  <LoaderCircle aria-hidden="true" className="size-4 animate-spin" />
                ) : (
                  <ShieldCheck aria-hidden="true" className="size-4" />
                )}
                {isSettingUpIdentity
                  ? "Configurando identidad…"
                  : profile.federationEnabled
                    ? "Verificar firma"
                    : profile.signingKeyId
                      ? "Verificar firma y habilitar federación"
                      : "Generar firma y habilitar federación"}
              </button>
            </section>
            <section className="space-y-4 rounded-2xl border border-amber-200 bg-amber-50/60 p-5 dark:border-amber-900/50 dark:bg-amber-950/20">
              <div>
                <h2 className="text-base font-semibold text-slate-900 dark:text-[#e9edef]">
                  Claves RSA de Realtime
                </h2>
                <p className="mt-1 text-sm leading-5 text-slate-600 dark:text-[#aebac1]">
                  Estas claves permiten a Quarkus emitir tokens para el gateway Rust.
                  La clave privada nunca se envía al navegador.
                </p>
              </div>
              {profile.realtimeKeys.state === "VALID" && profile.realtimeKeys.restartRequired && (
                <p className="rounded-xl border border-amber-300 bg-white/70 px-4 py-3 text-sm font-medium text-amber-900 dark:border-amber-800 dark:bg-[#202c33] dark:text-amber-200">
                  {profile.realtimeKeys.message}
                </p>
              )}
              {profile.realtimeKeys.state === "VALID" && profile.realtimeKeys.configured && (
                <p className="text-xs text-slate-600 dark:text-[#aebac1]">
                  Estado: claves activas. Identificador: {profile.realtimeKeys.keyId}
                </p>
              )}
              {profile.realtimeKeys.state !== "MISSING" &&
                profile.realtimeKeys.state !== "VALID" && (
                  <p className="rounded-xl border border-rose-200 bg-rose-50 px-4 py-3 text-sm text-rose-700 dark:border-rose-900/70 dark:bg-rose-950/40 dark:text-rose-300" role="alert">
                    {profile.realtimeKeys.message}
                  </p>
                )}
              {profile.realtimeKeys.generationAllowed && (
                <button
                  className="inline-flex h-11 items-center gap-2 rounded-xl bg-amber-700 px-5 text-sm font-semibold text-white transition hover:bg-amber-800 disabled:cursor-not-allowed disabled:opacity-60"
                  disabled={isGeneratingRealtimeKeys || isSaving || isUploadingImage}
                  onClick={() => void generateRealtimeKeys()}
                  type="button"
                >
                  {isGeneratingRealtimeKeys ? (
                    <LoaderCircle aria-hidden="true" className="size-4 animate-spin" />
                  ) : (
                    <ShieldCheck aria-hidden="true" className="size-4" />
                  )}
                  Generar claves de Realtime
                </button>
              )}
            </section>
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
                <div
                  aria-busy={isUploadingImage}
                  className={`rounded-2xl border-2 border-dashed p-4 transition ${
                    isDraggingImage
                      ? "border-indigo-500 bg-indigo-50 dark:bg-indigo-950/30"
                      : "border-slate-300 dark:border-[#374248]"
                  }`}
                  onDragLeave={() => setIsDraggingImage(false)}
                  onDragOver={(event) => {
                    event.preventDefault();
                    event.dataTransfer.dropEffect = "copy";
                    setIsDraggingImage(true);
                  }}
                  onDrop={handleImageDrop}
                >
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
                      <div className="flex size-20 items-center justify-center rounded-2xl border border-slate-200 text-slate-400 dark:border-[#374248] dark:text-[#8696a0]">
                        <Server aria-hidden="true" className="size-7" />
                      </div>
                    )}
                    <label className="inline-flex h-10 cursor-pointer items-center gap-2 rounded-xl border border-slate-200 px-4 text-sm font-semibold text-slate-700 transition hover:bg-slate-50 dark:border-[#374248] dark:text-[#e9edef] dark:hover:bg-[#202c33]">
                      {isUploadingImage ? (
                        <LoaderCircle aria-hidden="true" className="size-4 animate-spin" />
                      ) : (
                        <ImageUp aria-hidden="true" className="size-4" />
                      )}
                      {isUploadingImage ? "Subiendo…" : "Elegir otra imagen"}
                      <input
                        accept="image/png,image/jpeg,image/gif,image/bmp,image/x-ms-bmp,image/tiff,image/tif,image/webp,image/avif,.tif,.tiff"
                        className="sr-only"
                        disabled={isUploadingImage || isSaving}
                        onChange={uploadImage}
                        type="file"
                      />
                    </label>
                    <p className="text-sm text-slate-600 dark:text-[#aebac1]">
                      o arrastra y suelta una imagen aquí
                    </p>
                  </div>
                </div>
                <p className="text-xs text-slate-500 dark:text-[#8696a0]">
                  PNG, JPEG, GIF, BMP, TIFF, WebP o AVIF. Máximo 2 MB y 4
                  megapíxeles. WebP y AVIF se convierten en el navegador; todos
                  los formatos se guardan como PNG.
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
