"use client";

import {
  CheckCircle2,
  Clock3,
  Globe2,
  LoaderCircle,
  RefreshCw,
  Search,
  Send,
  ShieldCheck,
  Trash2,
  UsersRound,
} from "lucide-react";
import Image from "next/image";
import { sileo } from "sileo";
import { useCallback, useEffect, useState, type FormEvent } from "react";

type Alliance = {
  allianceId: string;
  serverId: string;
  domain: string;
  displayName: string | null;
  status: "PENDING" | "ACTIVE" | "SUSPENDED" | "REVOKED" | "EXPIRED";
  direction: "INCOMING" | "OUTGOING" | null;
  createdAt: string;
  expiresAt: string;
  localSignaturePresent: boolean;
  remoteSignaturePresent: boolean;
  canAccept: boolean;
  canRevoke: boolean;
};

type RemoteProfile = {
  title?: string;
  description?: string;
  imageUrl?: string;
  userCount?: number;
};

type RemotePreview = {
  serverId: string;
  origin: string;
  profile: RemoteProfile;
};

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null;
}

function isAlliance(value: unknown): value is Alliance {
  return (
    isRecord(value) &&
    typeof value.allianceId === "string" &&
    typeof value.serverId === "string" &&
    typeof value.domain === "string" &&
    (typeof value.displayName === "string" || value.displayName === null) &&
    ["PENDING", "ACTIVE", "SUSPENDED", "REVOKED", "EXPIRED"].includes(
      String(value.status),
    ) &&
    (value.direction === null ||
      value.direction === "INCOMING" ||
      value.direction === "OUTGOING") &&
    typeof value.createdAt === "string" &&
    typeof value.expiresAt === "string" &&
    typeof value.localSignaturePresent === "boolean" &&
    typeof value.remoteSignaturePresent === "boolean" &&
    typeof value.canAccept === "boolean" &&
    typeof value.canRevoke === "boolean"
  );
}

function responseMessage(value: unknown, fallback: string) {
  return isRecord(value) && typeof value.message === "string"
    ? value.message
    : fallback;
}

function isRemotePreview(value: unknown): value is RemotePreview {
  if (!isRecord(value) || typeof value.serverId !== "string" ||
      typeof value.origin !== "string" || !isRecord(value.profile)) {
    return false;
  }
  const { profile } = value;
  return (
    (profile.title === undefined || typeof profile.title === "string") &&
    (profile.description === undefined || typeof profile.description === "string") &&
    (profile.imageUrl === undefined || typeof profile.imageUrl === "string") &&
    (profile.userCount === undefined ||
      (typeof profile.userCount === "number" &&
        Number.isSafeInteger(profile.userCount) &&
        profile.userCount >= 0))
  );
}

async function readJson(response: Response): Promise<unknown> {
  try {
    return await response.json();
  } catch (error) {
    if (error instanceof SyntaxError) {
      const contentType = response.headers.get("content-type") ?? "desconocido";
      throw new Error(
        `Respuesta inválida del servidor (HTTP ${response.status}; ${contentType}).`,
      );
    }
    throw error;
  }
}

function formatDate(value: string) {
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? value : date.toLocaleString();
}

const statusNames: Record<Alliance["status"], string> = {
  PENDING: "Pendiente",
  ACTIVE: "Activa",
  SUSPENDED: "Suspendida",
  REVOKED: "Revocada",
  EXPIRED: "Vencida",
};

export function FederatedServers() {
  const [alliances, setAlliances] = useState<Alliance[]>([]);
  const [isLoading, setIsLoading] = useState(true);
  const [refreshing, setRefreshing] = useState(false);
  const [workingId, setWorkingId] = useState<string | null>(null);
  const [errorMessage, setErrorMessage] = useState("");
  const [remoteAddress, setRemoteAddress] = useState("");
  const [remotePreview, setRemotePreview] = useState<RemotePreview | null>(null);
  const [isInspecting, setIsInspecting] = useState(false);
  const [isSending, setIsSending] = useState(false);

  const loadAlliances = useCallback(async (isRefresh = false) => {
    if (isRefresh) setRefreshing(true);
    try {
      const response = await fetch("/api/admin/federation/alliances", {
        cache: "no-store",
        signal: AbortSignal.timeout(15_000),
      });
      setErrorMessage("");
      const result: unknown = await readJson(response);
      if (
        !response.ok ||
        !isRecord(result) ||
        !Array.isArray(result.alliances) ||
        !result.alliances.every(isAlliance)
      ) {
        throw new Error(
          responseMessage(result, "No se pudieron cargar las alianzas."),
        );
      }
      setAlliances(result.alliances);
    } catch (error) {
      setErrorMessage(
        error instanceof Error
          ? error.message
          : "No se pudieron cargar las alianzas.",
      );
    } finally {
      setIsLoading(false);
      setRefreshing(false);
    }
  }, []);

  useEffect(() => {
    void Promise.resolve().then(() => loadAlliances());
  }, [loadAlliances]);

  async function acceptRequest(alliance: Alliance) {
    if (!alliance.canAccept || workingId !== null) return;
    if (!window.confirm(`¿Aceptar la solicitud de ${alliance.domain}?`)) return;

    setWorkingId(alliance.allianceId);
    setErrorMessage("");
    try {
      const response = await fetch(
        `/api/admin/federation/alliances/${alliance.allianceId}/accept`,
        {
          method: "POST",
          signal: AbortSignal.timeout(15_000),
        },
      );
      const result: unknown = await readJson(response);
      if (!response.ok || !isRecord(result) || result.success !== true) {
        throw new Error(responseMessage(result, "No se pudo aceptar la solicitud."));
      }
      await loadAlliances();
      if (result.synchronized === false) {
        const message =
          "La solicitud se aceptó aquí, pero el servidor remoto no pudo recibir la confirmación.";
        setErrorMessage(message);
        sileo.error({ title: "Confirmación pendiente", description: message });
      } else {
        sileo.success({ title: "Solicitud de alianza aceptada" });
      }
    } catch (error) {
      const message =
        error instanceof Error ? error.message : "No se pudo aceptar la solicitud.";
      setErrorMessage(message);
      sileo.error({ title: "No se pudo aceptar", description: message });
    } finally {
      setWorkingId(null);
    }
  }

  async function revokeAlliance(alliance: Alliance) {
    if (!alliance.canRevoke || workingId !== null) return;
    const isRequest = alliance.status === "PENDING";
    const confirmation = isRequest
      ? `¿Rechazar la solicitud de ${alliance.domain}?`
      : `¿Revocar la alianza con ${alliance.domain}? Esta acción quedará registrada con una firma del servidor.`;
    if (!window.confirm(confirmation)) return;

    setWorkingId(alliance.allianceId);
    setErrorMessage("");
    try {
      const response = await fetch(
        `/api/admin/federation/alliances/${alliance.allianceId}/revoke`,
        {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ reasonCode: "ADMIN_REVOKED" }),
          signal: AbortSignal.timeout(15_000),
        },
      );
      const result: unknown = await readJson(response);
      if (!response.ok || !isRecord(result) || result.success !== true) {
        throw new Error(responseMessage(result, "No se pudo revocar la alianza."));
      }
      sileo.success({
        title: isRequest ? "Solicitud rechazada" : "Alianza revocada",
      });
      await loadAlliances();
    } catch (error) {
      const message =
        error instanceof Error ? error.message : "No se pudo revocar la alianza.";
      setErrorMessage(message);
      sileo.error({ title: "No se pudo revocar", description: message });
    } finally {
      setWorkingId(null);
    }
  }

  async function inspectRemoteServer(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setIsInspecting(true);
    setErrorMessage("");
    setRemotePreview(null);
    try {
      const response = await fetch("/api/admin/federation/preview", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ origin: remoteAddress }),
        signal: AbortSignal.timeout(30_000),
      });
      const result: unknown = await readJson(response);
      if (!response.ok || !isRecord(result) || !isRemotePreview(result.server)) {
        throw new Error(responseMessage(result, "No se pudo consultar ese servidor."));
      }
      setRemotePreview(result.server);
      setRemoteAddress(result.server.origin);
    } catch (error) {
      setErrorMessage(
        error instanceof Error ? error.message : "No se pudo consultar ese servidor.",
      );
    } finally {
      setIsInspecting(false);
    }
  }

  async function sendAllianceProposal() {
    if (!remotePreview || isSending) return;
    setIsSending(true);
    setErrorMessage("");
    try {
      const response = await fetch("/api/admin/federation/alliances/propose", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ origin: remotePreview.origin }),
        signal: AbortSignal.timeout(40_000),
      });
      const result: unknown = await readJson(response);
      if (!response.ok || !isRecord(result) || result.success !== true) {
        throw new Error(responseMessage(result, "No se pudo enviar la solicitud de alianza."));
      }
      sileo.success({ title: "Solicitud de alianza enviada" });
      setRemotePreview(null);
      setRemoteAddress("");
      await loadAlliances();
    } catch (error) {
      const message = error instanceof Error
        ? error.message
        : "No se pudo enviar la solicitud de alianza.";
      setErrorMessage(message);
      sileo.error({ title: "No se pudo enviar", description: message });
    } finally {
      setIsSending(false);
    }
  }

  const requests = alliances.filter(
    (alliance) => alliance.status === "PENDING" && alliance.direction === "INCOMING",
  );
  const others = alliances.filter(
    (alliance) =>
      alliance.status !== "REVOKED" &&
      alliance.status !== "EXPIRED" &&
      !(alliance.status === "PENDING" && alliance.direction === "INCOMING"),
  );

  function renderAlliance(alliance: Alliance) {
    const isWorking = workingId === alliance.allianceId;
    const isRequest = alliance.status === "PENDING";
    return (
      <article
        className="flex flex-col gap-4 border-b border-slate-100 p-5 last:border-b-0 dark:border-[#26343b] sm:flex-row sm:items-center"
        key={alliance.allianceId}
      >
        <div className="flex min-w-0 flex-1 items-start gap-3">
          <div className="flex size-11 shrink-0 items-center justify-center rounded-full bg-indigo-50 text-indigo-600 dark:bg-indigo-950/50 dark:text-indigo-300">
            <UsersRound aria-hidden="true" className="size-5" />
          </div>
          <div className="min-w-0">
            <div className="flex flex-wrap items-center gap-2">
              <h3 className="truncate text-sm font-semibold text-slate-900 dark:text-[#e9edef]">
                {alliance.displayName || alliance.domain}
              </h3>
              <span
                className={`inline-flex items-center gap-1 rounded-full px-2 py-0.5 text-xs font-medium ${
                  alliance.status === "ACTIVE"
                    ? "bg-emerald-50 text-emerald-700 dark:bg-emerald-950/40 dark:text-emerald-300"
                    : alliance.status === "PENDING"
                      ? "bg-amber-50 text-amber-700 dark:bg-amber-950/40 dark:text-amber-300"
                      : "bg-slate-100 text-slate-600 dark:bg-[#202c33] dark:text-[#aebac1]"
                }`}
              >
                {alliance.status === "ACTIVE" ? (
                  <CheckCircle2 aria-hidden="true" className="size-3.5" />
                ) : (
                  <Clock3 aria-hidden="true" className="size-3.5" />
                )}
                {statusNames[alliance.status]}
              </span>
            </div>
            <p className="mt-1 break-all text-sm text-slate-600 dark:text-[#aebac1]">
              {alliance.domain}
            </p>
            <p className="mt-1 text-xs text-slate-500 dark:text-[#8696a0]">
              {isRequest
                ? alliance.direction === "INCOMING"
                  ? `Solicitud recibida · ${formatDate(alliance.createdAt)}`
                  : `Solicitud enviada · ${formatDate(alliance.createdAt)}`
                : `Creada ${formatDate(alliance.createdAt)} · vence ${formatDate(alliance.expiresAt)}`}
            </p>
          </div>
        </div>

        <div className="flex shrink-0 flex-wrap gap-2 sm:justify-end">
          {alliance.canAccept && (
            <button
              className="inline-flex h-10 items-center gap-2 rounded-xl bg-indigo-600 px-4 text-sm font-semibold text-white transition hover:bg-indigo-700 disabled:cursor-not-allowed disabled:opacity-60"
              disabled={workingId !== null}
              onClick={() => void acceptRequest(alliance)}
              type="button"
            >
              {isWorking ? (
                <LoaderCircle aria-hidden="true" className="size-4 animate-spin" />
              ) : (
                <ShieldCheck aria-hidden="true" className="size-4" />
              )}
              Aceptar
            </button>
          )}
          {alliance.canRevoke && (
            <button
              className="inline-flex h-10 items-center gap-2 rounded-xl border border-rose-200 px-4 text-sm font-semibold text-rose-700 transition hover:bg-rose-50 disabled:cursor-not-allowed disabled:opacity-60 dark:border-rose-900/70 dark:text-rose-300 dark:hover:bg-rose-950/40"
              disabled={workingId !== null}
              onClick={() => void revokeAlliance(alliance)}
              type="button"
            >
              {isWorking ? (
                <LoaderCircle aria-hidden="true" className="size-4 animate-spin" />
              ) : (
                <Trash2 aria-hidden="true" className="size-4" />
              )}
              {isRequest ? "Rechazar" : "Eliminar alianza"}
            </button>
          )}
        </div>
      </article>
    );
  }

  return (
    <div className="p-4 sm:p-7 lg:p-10">
      <div className="mx-auto max-w-5xl space-y-6">
        <section className="rounded-3xl border border-slate-200/80 bg-white p-6 shadow-sm dark:border-[#26343b] dark:bg-[#111b21] sm:p-9">
          <div className="flex flex-wrap items-start justify-between gap-4">
            <div className="flex items-start gap-4">
              <div className="flex size-12 shrink-0 items-center justify-center rounded-2xl bg-indigo-50 text-indigo-600 dark:bg-indigo-950/50 dark:text-indigo-300">
                <UsersRound aria-hidden="true" className="size-6" />
              </div>
              <div>
                <h1 className="text-2xl font-semibold tracking-tight text-slate-950 dark:text-[#e9edef]">
                  Servidores confederados
                </h1>
                <p className="mt-2 max-w-2xl text-sm leading-6 text-slate-600 dark:text-[#aebac1]">
                  Revisa las solicitudes recibidas y administra las alianzas
                  directas de este servidor.
                </p>
              </div>
            </div>
            <button
              aria-label="Actualizar alianzas"
              className="inline-flex size-10 items-center justify-center rounded-xl border border-slate-200 text-slate-600 transition hover:bg-slate-50 disabled:opacity-50 dark:border-[#374248] dark:text-[#aebac1] dark:hover:bg-[#202c33]"
              disabled={refreshing || isLoading}
              onClick={() => void loadAlliances(true)}
              type="button"
            >
              {refreshing ? (
                <LoaderCircle aria-hidden="true" className="size-4 animate-spin" />
              ) : (
                <RefreshCw aria-hidden="true" className="size-4" />
              )}
            </button>
          </div>

          {errorMessage && (
            <p
              className="mt-6 rounded-xl border border-rose-200 bg-rose-50 px-4 py-3 text-sm text-rose-700 dark:border-rose-900/70 dark:bg-rose-950/40 dark:text-rose-300"
              role="alert"
            >
              {errorMessage}
            </p>
          )}

          <section className="mt-8 rounded-2xl border border-indigo-100 bg-indigo-50/60 p-5 dark:border-indigo-900/50 dark:bg-indigo-950/20">
            <div className="flex items-start gap-3">
              <div className="flex size-10 shrink-0 items-center justify-center rounded-xl bg-white text-indigo-600 dark:bg-[#202c33] dark:text-indigo-300">
                <Globe2 aria-hidden="true" className="size-5" />
              </div>
              <div>
                <h2 className="text-base font-semibold text-slate-900 dark:text-[#e9edef]">
                  Solicitar alianza con otro servidor
                </h2>
                <p className="mt-1 text-sm leading-5 text-slate-600 dark:text-[#aebac1]">
                  Escribe la dirección directa de la API del backend remoto. La
                  conexión federada es backend a backend; el frontend solo muestra
                  el perfil y no actúa como puente. Se probará HTTPS y luego HTTP.
                </p>
              </div>
            </div>

            <form className="mt-5 flex flex-col gap-3 sm:flex-row" onSubmit={inspectRemoteServer}>
              <input
                autoCapitalize="none"
                autoComplete="url"
                className="h-11 min-w-0 flex-1 rounded-xl border border-slate-200 bg-white px-3 text-sm text-slate-900 placeholder:text-slate-400 dark:border-[#374248] dark:bg-[#202c33] dark:text-[#e9edef]"
                onChange={(event) => {
                  setRemoteAddress(event.target.value);
                  setRemotePreview(null);
                }}
                placeholder="https://api.chat.ejemplo.com o http://192.168.1.43:9016"
                spellCheck={false}
                type="text"
                value={remoteAddress}
              />
              <button
                className="inline-flex h-11 shrink-0 items-center justify-center gap-2 rounded-xl bg-indigo-600 px-4 text-sm font-semibold text-white transition hover:bg-indigo-700 disabled:cursor-not-allowed disabled:opacity-60"
                disabled={isInspecting || isSending || !remoteAddress.trim()}
                type="submit"
              >
                {isInspecting ? (
                  <LoaderCircle aria-hidden="true" className="size-4 animate-spin" />
                ) : (
                  <Search aria-hidden="true" className="size-4" />
                )}
                Consultar servidor
              </button>
            </form>

            {remotePreview && (
              <div className="mt-5 rounded-2xl border border-slate-200 bg-white p-4 dark:border-[#374248] dark:bg-[#111b21]">
                <div className="flex items-start gap-4">
                  {remotePreview.profile.imageUrl && (
                    <Image
                      alt=""
                      className="size-16 shrink-0 rounded-2xl object-cover"
                      height={64}
                      src={remotePreview.profile.imageUrl}
                      unoptimized
                      width={64}
                    />
                  )}
                  <div className="min-w-0 flex-1">
                    <h3 className="text-sm font-semibold text-slate-900 dark:text-[#e9edef]">
                      {remotePreview.profile.title || "Servidor JChat reconocido"}
                    </h3>
                    <p className="mt-1 break-all text-xs text-slate-500 dark:text-[#8696a0]">
                      Backend conectado: {remotePreview.origin}
                    </p>
                    {remotePreview.profile.description && (
                      <p className="mt-3 whitespace-pre-wrap text-sm leading-5 text-slate-600 dark:text-[#aebac1]">
                        {remotePreview.profile.description}
                      </p>
                    )}
                    {typeof remotePreview.profile.userCount === "number" && (
                      <p className="mt-2 text-xs text-slate-500 dark:text-[#8696a0]">
                        {new Intl.NumberFormat().format(remotePreview.profile.userCount)} usuarios registrados
                      </p>
                    )}
                    {!remotePreview.profile.title &&
                      !remotePreview.profile.description &&
                      !remotePreview.profile.imageUrl &&
                      typeof remotePreview.profile.userCount !== "number" && (
                        <p className="mt-2 text-sm text-slate-600 dark:text-[#aebac1]">
                          Existe un servidor de JChat. El administrador no publica
                          información adicional del perfil.
                        </p>
                      )}
                  </div>
                </div>
                {remotePreview.origin.startsWith("http://") && (
                  <p className="mt-4 rounded-xl border border-amber-200 bg-amber-50 px-3 py-2 text-xs leading-5 text-amber-800 dark:border-amber-900/60 dark:bg-amber-950/30 dark:text-amber-200">
                    Esta conexión usa HTTP sin cifrado. La identidad y las firmas
                    se verifican, pero la información de red no viaja cifrada.
                  </p>
                )}
                <button
                  className="mt-4 inline-flex h-10 items-center gap-2 rounded-xl bg-indigo-600 px-4 text-sm font-semibold text-white transition hover:bg-indigo-700 disabled:cursor-not-allowed disabled:opacity-60"
                  disabled={isSending}
                  onClick={() => void sendAllianceProposal()}
                  type="button"
                >
                  {isSending ? (
                    <LoaderCircle aria-hidden="true" className="size-4 animate-spin" />
                  ) : (
                    <Send aria-hidden="true" className="size-4" />
                  )}
                  {isSending ? "Enviando…" : "Enviar solicitud de alianza"}
                </button>
              </div>
            )}
          </section>

          {isLoading ? (
            <div
              className="flex items-center gap-3 py-12 text-sm text-slate-500 dark:text-[#aebac1]"
              role="status"
            >
              <LoaderCircle aria-hidden="true" className="size-5 animate-spin" />
              Cargando servidores confederados…
            </div>
          ) : (
            <>
              <section className="mt-8">
                <div className="mb-3 flex items-center justify-between">
                  <h2 className="text-base font-semibold text-slate-900 dark:text-[#e9edef]">
                    Solicitudes recibidas
                  </h2>
                  <span className="rounded-full bg-amber-50 px-2.5 py-1 text-xs font-semibold text-amber-700 dark:bg-amber-950/40 dark:text-amber-300">
                    {requests.length}
                  </span>
                </div>
                <div className="overflow-hidden rounded-2xl border border-slate-200 dark:border-[#374248]">
                  {requests.length > 0 ? (
                    requests.map(renderAlliance)
                  ) : (
                    <p className="px-5 py-8 text-sm text-slate-500 dark:text-[#aebac1]">
                      No hay solicitudes de alianza pendientes.
                    </p>
                  )}
                </div>
              </section>

              <section className="mt-8">
                <h2 className="mb-3 text-base font-semibold text-slate-900 dark:text-[#e9edef]">
                  Alianzas y otras solicitudes
                </h2>
                <div className="overflow-hidden rounded-2xl border border-slate-200 dark:border-[#374248]">
                  {others.length > 0 ? (
                    others.map(renderAlliance)
                  ) : (
                    <p className="px-5 py-8 text-sm text-slate-500 dark:text-[#aebac1]">
                      Todavía no hay alianzas con otros servidores.
                    </p>
                  )}
                </div>
              </section>
            </>
          )}
        </section>
      </div>
    </div>
  );
}
