"use client";

import Link from "next/link";
import Image from "next/image";
import { useEffect, useRef, useState } from "react";
import { useTransitionRouter } from "next-view-transitions";
import type { AuthenticatedUser } from "@/types/auth";
import { LogoutButton } from "@/components/layout/LogoutButton";
import { ThemeToggle } from "@/components/theme/ThemeToggle";
import { readApiJson } from "@/lib/apiResponse";
import { getWebRealtimeClient } from "@/lib/realtime/WebRealtimeClient";
import { persistedMessages } from "@/lib/realtime/WebOperationStore";
import { directConversationId } from "@/lib/conversation/ConversationIdentity";

type IconName =
  | "archive"
  | "info"
  | "lock"
  | "message"
  | "more"
  | "plus"
  | "search"
  | "send"
  | "shield"
  | "users";

function Icon({
  name,
  className,
}: Readonly<{ name: IconName; className?: string }>) {
  const paths: Record<IconName, React.ReactNode> = {
    archive: <><rect width="20" height="5" x="2" y="3" rx="1" /><path d="M4 8v11h16V8M8 12h8" /></>,
    info: <><circle cx="12" cy="12" r="10" /><path d="M12 16v-4M12 8h.01" /></>,
    lock: <><rect width="16" height="11" x="4" y="11" rx="2" /><path d="M8 11V7a4 4 0 0 1 8 0v4" /></>,
    message: <><path d="M21 15a4 4 0 0 1-4 4H8l-5 3V7a4 4 0 0 1 4-4h10a4 4 0 0 1 4 4Z" /></>,
    more: <><circle cx="5" cy="12" r="1" /><circle cx="12" cy="12" r="1" /><circle cx="19" cy="12" r="1" /></>,
    plus: <path d="M12 5v14M5 12h14" />,
    search: <><circle cx="11" cy="11" r="7" /><path d="m20 20-4-4" /></>,
    send: <><path d="m22 2-7 20-4-9-9-4Z" /><path d="M22 2 11 13" /></>,
    shield: <><path d="M20 13c0 5-3.5 7.5-8 9-4.5-1.5-8-4-8-9V5l8-3 8 3Z" /><path d="m9 12 2 2 4-4" /></>,
    users: <><path d="M16 21v-2a4 4 0 0 0-4-4H6a4 4 0 0 0-4 4v2" /><circle cx="9" cy="7" r="4" /><path d="M22 21v-2a4 4 0 0 0-3-3.87M16 3.13a4 4 0 0 1 0 7.75" /></>,
  };
  return (
    <svg
      aria-hidden="true"
      className={className}
      fill="none"
      stroke="currentColor"
      strokeLinecap="round"
      strokeLinejoin="round"
      strokeWidth="2"
      viewBox="0 0 24 24"
    >
      {paths[name]}
    </svg>
  );
}

function getDisplayName(user: AuthenticatedUser) {
  return (
    [user.nombre, user.apellido].filter((part) => part?.trim()).join(" ") ||
    user.nombreUsuario
  );
}

function getInitials(name: string) {
  return name
    .split(/\s+/)
    .slice(0, 2)
    .map((part) => part.charAt(0))
    .join("")
    .toUpperCase();
}

export function ChatHome({ user }: Readonly<{ user: AuthenticatedUser }>) {
  const router = useTransitionRouter();
  const [androidDevices, setAndroidDevices] = useState<Array<{
    deviceId: string;
    name: string;
  }>>([]);
  const [targetDeviceId, setTargetDeviceId] = useState("");
  const [identityId, setIdentityId] = useState("");
  const [identityRef, setIdentityRef] = useState("");
  const [identityConfigured, setIdentityConfigured] = useState<boolean | null>(null);
  const [identityLoadError, setIdentityLoadError] = useState<string | null>(null);
  const [realtimeError, setRealtimeError] = useState<string | null>(null);
  const [conversationId, setConversationId] = useState("");
  const [messages, setMessages] = useState<Array<{
    id: string;
    text: string;
    mine: boolean;
    createdAt: number;
  }>>([]);
  const [draft, setDraft] = useState("");
  const [sendError, setSendError] = useState<string | null>(null);
  const [historyTransferStatus, setHistoryTransferStatus] = useState<string | null>(null);
  const [historyTransferBusy, setHistoryTransferBusy] = useState(false);
  const [historyTransferId, setHistoryTransferId] = useState<string | null>(null);
  const messagesEndRef = useRef<HTMLDivElement>(null);

  useEffect(() => {
    const realtime = getWebRealtimeClient();
    let active = true;
    if (identityConfigured === true) {
      void realtime.start().catch((error: unknown) => {
        if (!active) return;
        realtime.close();
        setRealtimeError(
          error instanceof Error ? error.message : "No se pudo conectar con Realtime.",
        );
      });
    } else {
      realtime.close();
    }
    const handleDeviceRevoked = () => {
      console.warn("[JChat session] Sesión revocada; iniciando cierre automático");
      realtime.close();
      void fetch("/bak/api/auth/revocation/ack", {
        method: "POST",
        credentials: "same-origin",
        cache: "no-store",
      }).then((response) => {
        console.info("[JChat session] Confirmación de revocación enviada", {
          httpStatus: response.status,
        });
      }).catch((error) => {
        console.error("[JChat session] Confirmación de revocación falló", error);
      }).finally(() => {
        void fetch("/bak/api/auth/logout", {
          method: "POST",
          credentials: "same-origin",
          cache: "no-store",
        }).finally(() => {
          console.info("[JChat session] Redirigiendo al login por sesión revocada");
          router.replace("/login?reason=session_revoked");
        });
      });
    };
    window.addEventListener("jchat:device-revoked", handleDeviceRevoked);
    return () => {
      active = false;
      window.removeEventListener("jchat:device-revoked", handleDeviceRevoked);
      realtime.close();
    };
  }, [identityConfigured, router]);

  useEffect(() => {
    let active = true;
    const loadDevices = async () => {
      setIdentityLoadError(null);
      try {
        const identityResponse = await fetch("/bak/api/identities/current", {
          credentials: "same-origin",
          cache: "no-store",
        });
        const identity = await readApiJson<{
          configured?: boolean;
          identityId?: string;
          identityRef?: string;
          message?: string;
        }>(identityResponse, "Consulta de identidad");
        if (!identityResponse.ok) {
          throw new Error(
            identity.message ??
              `No se pudo consultar la identidad (HTTP ${identityResponse.status}).`,
          );
        }
        if (!active) return;
        if (identity.configured !== true) {
          setIdentityConfigured(false);
          setIdentityId("");
          setIdentityRef("");
          setAndroidDevices([]);
          setTargetDeviceId("");
          return;
        }

        if (typeof identity.identityId !== "string" || typeof identity.identityRef !== "string") {
          throw new Error(
            "Quarkus indicó una identidad configurada, pero faltan sus identificadores.",
          );
        }

        const devicesResponse = await fetch("/bak/api/identities/devices", {
          credentials: "same-origin",
          cache: "no-store",
        });
        const devicesBody = await readApiJson<unknown>(
          devicesResponse,
          "Consulta de dispositivos",
        );
        if (devicesResponse.status === 409) {
          setIdentityConfigured(false);
          setIdentityId("");
          setIdentityRef("");
          setAndroidDevices([]);
          setTargetDeviceId("");
          return;
        }
        if (!devicesResponse.ok) {
          const message = typeof devicesBody === "object" &&
            devicesBody !== null &&
            "message" in devicesBody &&
            typeof devicesBody.message === "string"
            ? devicesBody.message
            : `No se pudieron consultar los dispositivos (HTTP ${devicesResponse.status}).`;
          throw new Error(message);
        }
        if (!Array.isArray(devicesBody)) {
          throw new Error("Quarkus devolvió una lista de dispositivos inválida.");
        }
        if (!active) return;

        const devices = devicesBody as Array<{
          deviceId: string;
          name?: string;
          type?: string;
          status?: string;
        }>;
        const android = devices
          .filter((device) => device.status === "ACTIVE" && device.type !== "WEB")
          .map((device) => ({
            deviceId: device.deviceId,
            name: device.name?.trim() || "Dispositivo Android",
          }));
        setIdentityId(identity.identityId);
        setIdentityRef(identity.identityRef);
        setIdentityConfigured(true);
        setAndroidDevices(android);
        setTargetDeviceId((current) => current || android[0]?.deviceId || "");
      } catch (error) {
        if (!active) return;
        console.error("[JChat web] No se pudo cargar la identidad y sus dispositivos.", error);
        setIdentityConfigured(null);
        setIdentityLoadError(
          error instanceof Error
            ? error.message
            : "No se pudo verificar la identidad del servidor.",
        );
        setIdentityId("");
        setIdentityRef("");
        setAndroidDevices([]);
        setTargetDeviceId("");
      }
    };
    void loadDevices();

    const handleMessage = (event: Event) => {
      const delivery = (event as CustomEvent<{
        message_id: string;
        operation_id?: string;
        sender_identity_id?: string;
        sender_device_id?: string;
        encrypted_payload: string;
        client_created_at?: number;
      }>).detail;
      if (!delivery) return;
      try {
        const encoded = delivery.encrypted_payload.replace(/-/g, "+").replace(/_/g, "/");
        const binary = atob(encoded);
        const bytes = Uint8Array.from(binary, (character) => character.charCodeAt(0));
        const text = new TextDecoder().decode(bytes);
        setMessages((current) => {
          if (current.some((message) => message.id === delivery.message_id)) return current;
          return [...current, {
            id: delivery.message_id,
            text,
            mine: false,
            createdAt: delivery.client_created_at ?? Date.now(),
          }];
        });
        if (delivery.sender_identity_id && delivery.sender_device_id) {
          getWebRealtimeClient().markRead(
            delivery.message_id,
            delivery.sender_identity_id,
            delivery.sender_device_id,
            delivery.operation_id || delivery.message_id,
          );
        }
      } catch {
        return;
      }
    };
    window.addEventListener("jchat:realtime-message", handleMessage);
    return () => {
      active = false;
      window.removeEventListener("jchat:realtime-message", handleMessage);
    };
  }, []);

  useEffect(() => {
    messagesEndRef.current?.scrollIntoView({ block: "end" });
  }, [messages]);

  useEffect(() => {
    if (!identityRef || typeof window === "undefined") return;
    void directConversationId(window.location.origin, identityRef, identityRef)
      .then(setConversationId)
      .catch(() => setConversationId(""));
  }, [identityRef]);

  useEffect(() => {
    if (!identityId || !conversationId) return;
    let active = true;
    void (async () => {
      const realtime = getWebRealtimeClient();
      await realtime.start().catch(() => undefined);
      const scopeKey = `${identityId}:${realtime.getDeviceId() ?? "unknown"}`;
      const persisted = await persistedMessages(scopeKey, conversationId);
      if (!active) return;
      setMessages(persisted
        .sort((left, right) => left.clientCreatedAt - right.clientCreatedAt)
        .map((message) => ({
          id: message.messageId,
          text: message.text,
          mine: message.isMine,
          createdAt: message.clientCreatedAt,
        })));
    })();
    return () => {
      active = false;
    };
  }, [identityId, conversationId]);

  useEffect(() => {
    const handleTransferStarted = (event: Event) => {
      const detail = (event as CustomEvent<{
        transferId?: string;
        totalBlocks?: number;
      }>).detail;
      setHistoryTransferId(detail?.transferId ?? null);
      setHistoryTransferStatus(
        `Recibiendo historial (${detail?.totalBlocks ?? 0} bloques)...`,
      );
      setHistoryTransferBusy(true);
    };
    const handleTransferProgress = (event: Event) => {
      const detail = (event as CustomEvent<{
        blockIndex?: number;
        totalBlocks?: number;
      }>).detail;
      if (detail?.blockIndex !== undefined && detail.totalBlocks !== undefined) {
        setHistoryTransferStatus(
          `Recibiendo historial: ${detail.blockIndex + 1}/${detail.totalBlocks}`,
        );
      }
    };
    const handleTransferComplete = async () => {
      setHistoryTransferStatus("Historial importado y guardado en este navegador.");
      setHistoryTransferBusy(false);
      setHistoryTransferId(null);
      if (!identityId || !conversationId) return;
      try {
        const realtime = getWebRealtimeClient();
        const scopeKey = `${identityId}:${realtime.getDeviceId() ?? "unknown"}`;
        const persisted = await persistedMessages(scopeKey, conversationId);
        setMessages(persisted
          .sort((left, right) => left.clientCreatedAt - right.clientCreatedAt)
          .map((message) => ({
            id: message.messageId,
            text: message.text,
            mine: message.isMine,
            createdAt: message.clientCreatedAt,
          })));
      } catch (error) {
        console.error("[JChat web] No se pudo recargar el historial importado.", error);
        setHistoryTransferStatus("El historial se guardó, pero no se pudo actualizar la vista.");
      }
    };
    const handleTransferError = (event: Event) => {
      const detail = (event as CustomEvent<{ message?: string }>).detail;
      setHistoryTransferStatus(detail?.message ?? "Falló la transferencia del historial.");
      setHistoryTransferBusy(false);
    };
    const handleTransferCancelled = () => {
      setHistoryTransferStatus("La transferencia de historial fue cancelada.");
      setHistoryTransferBusy(false);
      setHistoryTransferId(null);
    };
    window.addEventListener("jchat:history-transfer-started", handleTransferStarted);
    window.addEventListener("jchat:history-transfer-progress", handleTransferProgress);
    window.addEventListener("jchat:history-transfer-complete", handleTransferComplete);
    window.addEventListener("jchat:history-transfer-error", handleTransferError);
    window.addEventListener("jchat:history-transfer-cancelled", handleTransferCancelled);
    return () => {
      window.removeEventListener("jchat:history-transfer-started", handleTransferStarted);
      window.removeEventListener("jchat:history-transfer-progress", handleTransferProgress);
      window.removeEventListener("jchat:history-transfer-complete", handleTransferComplete);
      window.removeEventListener("jchat:history-transfer-error", handleTransferError);
      window.removeEventListener("jchat:history-transfer-cancelled", handleTransferCancelled);
    };
  }, [identityId, conversationId]);

  const requestHistoryTransfer = async () => {
    if (!targetDeviceId) return;
    setHistoryTransferBusy(true);
    setHistoryTransferStatus("Solicitando el historial al dispositivo Android...");
    try {
      const transferId = await getWebRealtimeClient().requestHistoryTransfer(targetDeviceId);
      setHistoryTransferId(transferId);
    } catch (error) {
      setHistoryTransferBusy(false);
      setHistoryTransferStatus(
        error instanceof Error ? error.message : "No se pudo solicitar el historial.",
      );
    }
  };

  const cancelHistoryTransfer = async () => {
    if (!historyTransferId) return;
    try {
      await getWebRealtimeClient().cancelHistoryTransfer(historyTransferId);
    } catch (error) {
      setHistoryTransferStatus(
        error instanceof Error ? error.message : "No se pudo cancelar la transferencia.",
      );
    }
  };

  const sendDraft = async () => {
    if (!identityId || !targetDeviceId || !draft.trim() || !conversationId) return;
    const realtime = getWebRealtimeClient();
    const text = draft.trim();
    setSendError(null);
    try {
      const operation = await realtime.queueText(
        identityId,
        targetDeviceId,
        conversationId,
        text,
      );
      if (!operation) return;
      setMessages((current) => [...current, {
        id: operation.messageId,
        text,
        mine: true,
        createdAt: operation.clientCreatedAt,
      }]);
      setDraft("");
    } catch (error) {
      console.error("[JChat web] No se pudo guardar el mensaje pendiente.", error);
      setSendError("No se pudo guardar el mensaje localmente. Inténtalo de nuevo.");
    }
  };

  const displayName = getDisplayName(user);
  const initials = getInitials(displayName);
  const isAdmin = user.roles.includes("ROLE_ADMIN");

  return (
    <div className="flex h-[100dvh] min-h-[480px] overflow-hidden bg-[#f0f2f5] text-slate-900 dark:bg-[#0b141a] dark:text-[#e9edef]">
      <aside className="hidden w-[62px] shrink-0 flex-col items-center border-r border-slate-200 bg-white py-3 dark:border-[#26343b] dark:bg-[#202c33] sm:flex">
        <Link
          aria-label="Ir a chats"
          className="mb-5 flex size-10 items-center justify-center rounded-full shadow-lg shadow-black/20"
          href="/"
        >
          <Image
            alt="JChat"
            className="size-10 rounded-full"
            height={40}
            src="/img/logo.png"
            width={40}
          />
        </Link>

        <nav aria-label="Navegación principal" className="flex flex-col gap-2">
          <Link
            aria-current="page"
            aria-label="Chats"
            className="flex size-10 items-center justify-center rounded-full bg-emerald-50 text-emerald-700 dark:bg-[#374248] dark:text-[#e9edef]"
            href="/"
            title="Chats"
          >
            <Icon name="message" className="size-5" />
          </Link>
          <Link
            aria-label="Contactos"
            className="flex size-10 items-center justify-center rounded-full text-slate-500 transition hover:bg-slate-100 hover:text-slate-900 dark:text-[#aebac1] dark:hover:bg-[#374248] dark:hover:text-white"
            href="/dashboard/contacts"
            title="Contactos"
          >
            <Icon name="users" className="size-5" />
          </Link>
          <Link
            aria-label="Archivos"
            className="flex size-10 items-center justify-center rounded-full text-slate-500 transition hover:bg-slate-100 hover:text-slate-900 dark:text-[#aebac1] dark:hover:bg-[#374248] dark:hover:text-white"
            href="/dashboard/files"
            title="Archivos"
          >
            <Icon name="archive" className="size-5" />
          </Link>
        </nav>

        <div className="mt-auto flex flex-col items-center gap-3">
          {isAdmin && (
            <Link
              aria-label="Administración"
              className="flex size-10 items-center justify-center rounded-full text-slate-500 transition hover:bg-slate-100 hover:text-emerald-700 dark:text-[#aebac1] dark:hover:bg-[#374248] dark:hover:text-[#00a884]"
              href="/admin"
              title="Administración"
            >
              <Icon name="shield" className="size-5" />
            </Link>
          )}
          <div
            aria-label={displayName}
            className="flex size-9 items-center justify-center rounded-full bg-emerald-100 text-xs font-semibold text-emerald-800 ring-1 ring-emerald-200 dark:bg-[#005c4b] dark:text-[#d9fdd3] dark:ring-white/10"
            title={`${displayName} · ${user.correo}`}
          >
            {initials}
          </div>
          <LogoutButton className="flex size-9 items-center justify-center rounded-full text-slate-500 transition hover:bg-slate-100 hover:text-slate-900 disabled:opacity-60 dark:text-[#aebac1] dark:hover:bg-[#374248] dark:hover:text-white" />
        </div>
      </aside>

      <div className="flex min-w-0 flex-1">
        <section
          aria-label="Conversaciones"
          className="flex w-full min-w-0 flex-col border-r border-slate-200 bg-white sm:w-[360px] sm:shrink-0 lg:w-[420px] dark:border-[#26343b] dark:bg-[#111b21]"
        >
          <header className="flex h-16 shrink-0 items-center justify-between px-5">
            <Link
              aria-label="JChat, chats"
              className="flex items-center"
              href="/"
            >
              <Image
                alt="JChat"
                className="size-9 rounded-lg"
                height={36}
                src="/img/logo.png"
                width={36}
              />
            </Link>
            <div className="flex items-center gap-2">
              {isAdmin && (
                <Link
                  className="inline-flex h-9 items-center gap-1.5 rounded-full bg-slate-100 px-3 text-xs font-medium text-slate-700 transition hover:bg-slate-200 hover:text-slate-950 dark:bg-[#202c33] dark:text-[#d1d7db] dark:hover:bg-[#2a3942] dark:hover:text-white"
                  href="/admin"
                >
                  <Icon name="shield" className="size-4 text-emerald-600 dark:text-[#00a884]" />
                  <span className="hidden md:inline">Admin</span>
                </Link>
              )}
              <ThemeToggle />
              <Link
                aria-label="Iniciar un chat"
                className="flex size-9 items-center justify-center rounded-full bg-[#00a884] text-[#062e25] transition hover:bg-[#06cf9c]"
                href="/dashboard/contacts"
                title="Iniciar un chat"
              >
                <Icon name="plus" className="size-5" />
              </Link>
              <span
                aria-hidden="true"
                className="flex size-9 items-center justify-center rounded-full text-slate-500 dark:text-[#aebac1]"
              >
                <Icon name="more" className="size-5" />
              </span>
            </div>
          </header>

          {identityConfigured === false && (
            <div
              className="mx-3 mb-2 rounded-lg border border-amber-300 bg-amber-50 px-3 py-2 text-xs text-amber-950 dark:border-amber-900 dark:bg-amber-950/40 dark:text-amber-100"
              role="status"
            >
              <p className="font-semibold">Identidad no vinculada</p>
              <p className="mt-1">
                Esta cuenta todavía no tiene una identidad vinculada. Vincúlala desde JChat
                Android y vuelve a cargar esta página.
              </p>
            </div>
          )}
          {identityLoadError && (
            <div
              className="mx-3 mb-2 rounded-lg border border-red-300 bg-red-50 px-3 py-2 text-xs text-red-900 dark:border-red-900 dark:bg-red-950/40 dark:text-red-100"
              role="alert"
            >
              No se pudo verificar la identidad: {identityLoadError}
            </div>
          )}
          {realtimeError && (
            <div
              className="mx-3 mb-2 rounded-lg border border-red-300 bg-red-50 px-3 py-2 text-xs text-red-900 dark:border-red-900 dark:bg-red-950/40 dark:text-red-100"
              role="alert"
            >
              No se pudo registrar o conectar este navegador a Realtime: {realtimeError}
            </div>
          )}

          <div className="px-3 pb-3">
            <label className="flex h-[38px] items-center gap-3 rounded-lg bg-slate-100 px-3.5 text-slate-500 dark:bg-[#202c33] dark:text-[#8696a0]">
              <Icon name="search" className="size-4 shrink-0" />
              <input
                aria-label="Buscar conversación"
                className="w-full bg-transparent text-[13px] text-slate-800 outline-none placeholder:text-slate-500 disabled:cursor-not-allowed dark:text-[#e9edef] dark:placeholder:text-[#8696a0]"
                disabled
                placeholder="Buscar un chat o iniciar uno nuevo"
                type="search"
              />
            </label>
          </div>

          <div className="flex items-center gap-2 overflow-x-auto px-3 pb-3">
            <span className="shrink-0 rounded-full bg-emerald-100 px-3.5 py-1.5 text-xs font-medium text-emerald-800 dark:bg-[#005c4b] dark:text-[#d9fdd3]">
              Todos
            </span>
            <span className="shrink-0 rounded-full border border-slate-200 px-3.5 py-1.5 text-xs text-slate-500 dark:border-[#374248] dark:text-[#aebac1]">
              No leídos
            </span>
            <span className="shrink-0 rounded-full border border-slate-200 px-3.5 py-1.5 text-xs text-slate-500 dark:border-[#374248] dark:text-[#aebac1]">
              Favoritos
            </span>
          </div>

          <div className="flex min-h-0 flex-1 flex-col items-center justify-center border-t border-slate-200 px-7 text-center dark:border-[#26343b]">
            <div className="mb-4 flex size-14 items-center justify-center rounded-full bg-emerald-50 text-emerald-700 dark:bg-[#202c33] dark:text-[#00a884]">
              <Icon name="message" className="size-6" />
            </div>
            <h1 className="text-sm font-medium text-slate-900 dark:text-[#e9edef]">
              Tus chats aparecerán aquí
            </h1>
            <p className="mt-2 max-w-[250px] text-xs leading-5 text-slate-500 dark:text-[#8696a0]">
              Todavía no tienes conversaciones. Busca un contacto para empezar.
            </p>
            <Link
              className="mt-4 inline-flex h-9 items-center gap-2 rounded-full bg-emerald-600 px-4 text-xs font-semibold text-white transition hover:bg-emerald-700 dark:bg-[#00a884] dark:text-[#062e25] dark:hover:bg-[#06cf9c]"
              href="/dashboard/contacts"
            >
              <Icon name="users" className="size-4" />
              Ver contactos
            </Link>
          </div>

          <div className="hidden items-center justify-center gap-2 border-t border-slate-200 px-3 py-3 text-[11px] text-slate-500 dark:border-[#26343b] dark:text-[#8696a0] lg:flex">
            <Icon name="info" className="size-3.5 text-amber-600 dark:text-amber-400" />
            Historial Web sin cifrado local (temporal)
          </div>

          <nav
            aria-label="Accesos rápidos"
            className="flex shrink-0 items-center justify-around border-t border-slate-200 bg-slate-50 px-2 py-2 dark:border-[#26343b] dark:bg-[#202c33] sm:hidden"
          >
            <Link className="flex flex-col items-center gap-1 px-4 py-1 text-emerald-700 dark:text-[#00a884]" href="/">
              <Icon name="message" className="size-5" />
              <span className="text-[10px] font-medium">Chats</span>
            </Link>
            <Link className="flex flex-col items-center gap-1 px-4 py-1 text-slate-500 dark:text-[#aebac1]" href="/dashboard/contacts">
              <Icon name="users" className="size-5" />
              <span className="text-[10px] font-medium">Contactos</span>
            </Link>
            <Link className="flex flex-col items-center gap-1 px-4 py-1 text-slate-500 dark:text-[#aebac1]" href="/dashboard/files">
              <Icon name="archive" className="size-5" />
              <span className="text-[10px] font-medium">Archivos</span>
            </Link>
            {isAdmin && (
              <Link className="flex flex-col items-center gap-1 px-4 py-1 text-slate-500 dark:text-[#aebac1]" href="/admin">
                <Icon name="shield" className="size-5" />
                <span className="text-[10px] font-medium">Admin</span>
              </Link>
            )}
          </nav>
        </section>

        <section
          aria-label="Área de conversación"
          className="relative hidden min-w-0 flex-1 flex-col overflow-hidden bg-[#f0f2f5] sm:flex dark:bg-[#0b141a]"
        >
          <div className="pointer-events-none absolute inset-0 opacity-[0.08] [background-image:radial-gradient(#64748b_0.7px,transparent_0.7px)] [background-size:22px_22px] dark:opacity-[0.12] dark:[background-image:radial-gradient(#91a4ad_0.7px,transparent_0.7px)]" />
          <header className="relative z-10 flex h-16 shrink-0 items-center justify-between border-b border-slate-200 bg-white px-5 dark:border-[#26343b] dark:bg-[#202c33]">
            <div>
              <h2 className="text-sm font-semibold text-slate-900 dark:text-[#e9edef]">
                Dispositivo vinculado
              </h2>
              <p className="mt-0.5 text-xs text-slate-500 dark:text-[#8696a0]">
                {androidDevices.find((device) => device.deviceId === targetDeviceId)?.name
                  ?? "Esperando Android"}
              </p>
            </div>
            <div className="flex items-center gap-2">
              {androidDevices.length > 1 && (
                <select
                  aria-label="Dispositivo Android"
                  className="rounded-lg border border-slate-200 bg-white px-3 py-2 text-xs dark:border-[#374248] dark:bg-[#111b21] dark:text-[#e9edef]"
                  value={targetDeviceId}
                  onChange={(event) => setTargetDeviceId(event.target.value)}
                >
                  {androidDevices.map((device) => (
                    <option key={device.deviceId} value={device.deviceId}>
                      {device.name}
                    </option>
                  ))}
                </select>
              )}
              <button
                className="rounded-lg border border-slate-200 px-3 py-2 text-xs font-medium disabled:opacity-50 dark:border-[#374248]"
                disabled={!identityId || !targetDeviceId || historyTransferBusy}
                onClick={requestHistoryTransfer}
                type="button"
              >
                Importar historial
              </button>
              {historyTransferBusy && historyTransferId && (
                <button
                  className="rounded-lg border border-red-300 px-3 py-2 text-xs font-medium text-red-700 dark:border-red-900 dark:text-red-300"
                  onClick={cancelHistoryTransfer}
                  type="button"
                >
                  Cancelar
                </button>
              )}
            </div>
          </header>
          <div className="relative z-10 flex min-h-0 flex-1 flex-col">
            <div className="min-h-0 flex-1 overflow-y-auto px-6 py-5">
              {messages.length === 0 ? (
                <div className="flex h-full items-center justify-center">
                  <p className="max-w-xs text-center text-sm text-slate-500 dark:text-[#8696a0]">
                    {androidDevices.length === 0
                      ? "No hay ningún dispositivo Android activo."
                      : "Todavía no hay mensajes. Escribe abajo para enviar el primero desde Web; lo recibirás en Android."}
                  </p>
                </div>
              ) : (
                <div className="mx-auto flex max-w-3xl flex-col gap-2">
                  {messages.map((message) => (
                    <div
                      key={message.id}
                      className={`flex ${message.mine ? "justify-end" : "justify-start"}`}
                    >
                      <div
                        className={`max-w-[75%] rounded-2xl px-4 py-2 text-sm ${
                          message.mine
                            ? "bg-[#00a884] text-[#062e25]"
                            : "bg-white text-slate-900 shadow-sm dark:bg-[#202c33] dark:text-[#e9edef]"
                        }`}
                      >
                        {message.text}
                      </div>
                    </div>
                  ))}
                  <div ref={messagesEndRef} />
                </div>
              )}
            </div>
            <form
              className="flex shrink-0 items-end gap-2 border-t border-slate-200 bg-slate-50 p-3 dark:border-[#26343b] dark:bg-[#202c33]"
              onSubmit={(event) => {
                event.preventDefault();
                sendDraft();
              }}
            >
              <textarea
                aria-label="Mensaje"
                className="max-h-32 min-h-11 flex-1 resize-none rounded-2xl border border-slate-200 bg-white px-4 py-3 text-sm outline-none focus:border-emerald-500 dark:border-[#374248] dark:bg-[#111b21] dark:text-[#e9edef]"
                placeholder="Escribe un mensaje"
                rows={1}
                value={draft}
                onChange={(event) => setDraft(event.target.value)}
                onKeyDown={(event) => {
                  if (event.key === "Enter" && !event.shiftKey) {
                    event.preventDefault();
                    sendDraft();
                  }
                }}
              />
              <button
                aria-label="Enviar mensaje"
                className="flex size-11 items-center justify-center rounded-full bg-[#00a884] text-[#062e25] disabled:cursor-not-allowed disabled:opacity-50"
                disabled={!identityId || !targetDeviceId || !draft.trim()}
                type="submit"
              >
                <Icon name="send" className="size-5" />
              </button>
            </form>
            {sendError && (
              <p className="px-4 pb-2 text-sm text-red-600 dark:text-red-400" role="alert">
                {sendError}
              </p>
            )}
            {historyTransferStatus && (
              <p
                className="px-4 pb-2 text-sm text-slate-600 dark:text-[#aebac1]"
                role="status"
              >
                {historyTransferStatus}
              </p>
            )}
          </div>
        </section>
      </div>
    </div>
  );
}
