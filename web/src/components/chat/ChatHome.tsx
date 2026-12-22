"use client";

import Link from "next/link";
import Image from "next/image";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { useTransitionRouter } from "next-view-transitions";
import {
  ArrowLeft,
  CheckCheck,
  Download,
  Mic,
  MessageCircleMore,
  MoreVertical,
  Paperclip,
  Phone,
  Search,
  Smile,
  Video,
} from "lucide-react";
import type { AuthenticatedUser } from "@/types/auth";
import { ImageViewer, type ImageViewerItem } from "@/components/chat/ImageViewer";
import { LogoutButton } from "@/components/layout/LogoutButton";
import { ThemeToggle } from "@/components/theme/ThemeToggle";
import { readApiJson } from "@/lib/apiResponse";
import { getWebRealtimeClient } from "@/lib/realtime/WebRealtimeClient";
import {
  decodeWebMessagePayload,
  WEB_DELETED_MESSAGE_PLACEHOLDER,
} from "@/lib/realtime/WebMessagePayload";
import { groupAdjacentImageCaptions } from "@/lib/realtime/WebMessageGrouping";
import {
  activeHistoryTransfers,
  hasCompletedHistoryTransfer,
  persistedConversations,
  persistedContactNames,
  persistedProfile,
  persistedProfiles,
  persistedMessages,
  putPersistedConversation,
  putPersistedProfile,
  type PersistedWebConversation,
  type PersistedWebContactName,
  type PersistedWebMessage,
} from "@/lib/realtime/WebOperationStore";

type IconName =
  | "archive"
  | "copy"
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
    copy: <><rect width="14" height="14" x="8" y="8" rx="2" /><path d="M4 16c-1.1 0-2-.9-2-2V4c0-1.1.9-2 2-2h10c1.1 0 2 .9 2 2" /></>,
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

function getDisplayName(username: string, email: string) {
  const publicName = username.trim();
  return publicName ? `~ ${publicName}` : email;
}

function getInitials(name: string) {
  return name
    .split(/\s+/)
    .slice(0, 2)
    .map((part) => part.charAt(0))
    .join("")
    .toUpperCase();
}

function formatMessageTime(timestamp: number) {
  return new Intl.DateTimeFormat("es", {
    hour: "numeric",
    minute: "2-digit",
  }).format(new Date(timestamp));
}

function formatConversationTime(timestamp: number) {
  const date = new Date(timestamp);
  const today = new Date();
  const yesterday = new Date();
  yesterday.setDate(today.getDate() - 1);
  if (date.toDateString() === today.toDateString()) return formatMessageTime(timestamp);
  if (date.toDateString() === yesterday.toDateString()) return "Ayer";
  return new Intl.DateTimeFormat("es", {
    day: "numeric",
    month: "short",
  }).format(date);
}

function formatMessageDay(timestamp: number) {
  const date = new Date(timestamp);
  const today = new Date();
  const yesterday = new Date();
  yesterday.setDate(today.getDate() - 1);
  if (date.toDateString() === today.toDateString()) return "Hoy";
  if (date.toDateString() === yesterday.toDateString()) return "Ayer";
  return new Intl.DateTimeFormat("es", {
    weekday: "long",
    day: "numeric",
    month: "long",
  }).format(date);
}

function formatImageSize(bytes: number) {
  return bytes >= 1024 * 1024
    ? `${(bytes / (1024 * 1024)).toFixed(1)} MB`
    : `${Math.max(1, Math.round(bytes / 1024))} KB`;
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
  const [chatLoadError, setChatLoadError] = useState<string | null>(null);
  const [conversationId, setConversationId] = useState("");
  const [conversationSearch, setConversationSearch] = useState("");
  const [conversationFilter, setConversationFilter] = useState<"all" | "direct" | "group">("all");
  const [conversations, setConversations] = useState<PersistedWebConversation[]>([]);
  const [savedContactNames, setSavedContactNames] = useState<Record<string, string>>({});
  const [allMessages, setAllMessages] = useState<PersistedWebMessage[]>([]);
  const [profileUsernameOverride, setProfileUsernameOverride] = useState<{
    sourceUser: AuthenticatedUser;
    value: string;
  } | null>(null);
  const [profilePictureOverride, setProfilePictureOverride] = useState<{
    sourceUser: AuthenticatedUser;
    value: string | null;
  } | null>(null);
  const [profileAvatars, setProfileAvatars] = useState<Record<string, string>>({});
  const [draft, setDraft] = useState("");
  const [imageViewerOperationId, setImageViewerOperationId] = useState<string | null>(null);
  const [messageSearch, setMessageSearch] = useState("");
  const [messageSearchOpen, setMessageSearchOpen] = useState(false);
  const [conversationToolsOpen, setConversationToolsOpen] = useState(false);
  const [mobileChatOpen, setMobileChatOpen] = useState(false);
  const [sendError, setSendError] = useState<string | null>(null);
  const [historyTransferStatus, setHistoryTransferStatus] = useState<string | null>(null);
  const [historyTransferBusy, setHistoryTransferBusy] = useState(false);
  const [historyTransferId, setHistoryTransferId] = useState<string | null>(null);
  const [realtimeReady, setRealtimeReady] = useState(false);
  const automaticHistoryRequestKey = useRef("");
  const [transferDiagnostics, setTransferDiagnostics] = useState<string[]>([]);
  const [diagnosticCopied, setDiagnosticCopied] = useState(false);
  const [deviceRebindBusy, setDeviceRebindBusy] = useState(false);
  const messagesEndRef = useRef<HTMLDivElement>(null);
  const profileUsername = profileUsernameOverride?.sourceUser === user
    ? profileUsernameOverride.value
    : user.nombreUsuario;
  const profilePicture = profilePictureOverride?.sourceUser === user
    ? profilePictureOverride.value
    : user.picture ?? null;

  const recordDiagnostic = useCallback((message: string) => {
    const entry = `${new Date().toISOString()} ${message}`;
    setTransferDiagnostics((current) => [...current, entry].slice(-100));
  }, []);

  const refreshChats = useCallback(async () => {
    if (!identityId) return;
    const realtime = getWebRealtimeClient();
    const deviceId = realtime.getDeviceId();
    if (!deviceId) throw new Error("Realtime no identificó este navegador.");
    const scopeKey = `${identityId}:${deviceId}`;
    const [storedConversations, storedMessages, storedContactNames] = await Promise.all([
      persistedConversations(scopeKey),
      persistedMessages(scopeKey),
      persistedContactNames(scopeKey),
    ]);
    const orderedMessages = storedMessages
      .map((message) => {
        if (message.deletedForEveryone) {
          return {
            ...message,
            messageType: "TEXT" as const,
            text: WEB_DELETED_MESSAGE_PLACEHOLDER,
          };
        }
        const content = decodeWebMessagePayload(message.encryptedPayload);
        return content.messageType === "IMAGE"
          ? { ...message, messageType: content.messageType, text: content.text }
          : message;
      })
      .sort((left, right) => left.clientCreatedAt - right.clientCreatedAt);
    const lastActivity = new Map<string, number>();
    for (const message of orderedMessages) {
      lastActivity.set(message.conversationId, message.clientCreatedAt);
    }
    const orderedConversations = storedConversations
      .filter((conversation) => conversation.peerIdentityId !== identityId)
      .sort(
        (left, right) =>
          (lastActivity.get(right.conversationId) ?? right.lastActivityAt) -
          (lastActivity.get(left.conversationId) ?? left.lastActivityAt),
      );
    setConversations(orderedConversations);
    setSavedContactNames(Object.fromEntries(storedContactNames
      .filter(
        (contact): contact is PersistedWebContactName & { localName: string } =>
          contact.localName !== null,
      )
      .map((contact) => [
        contact.contactIdentityId.toLowerCase(),
        contact.localName,
      ])));
    setAllMessages(orderedMessages);
    setChatLoadError(null);
    setConversationId((current) =>
      orderedConversations.some((conversation) => conversation.conversationId === current)
        ? current
        : orderedConversations[0]?.conversationId ?? "",
    );
  }, [identityId]);

  const messages = useMemo(
    () => allMessages
      .filter((message) => message.conversationId === conversationId)
      .sort((left, right) => left.clientCreatedAt - right.clientCreatedAt),
    [allMessages, conversationId],
  );
  const imageCaptions = useMemo(
    () => groupAdjacentImageCaptions(messages),
    [messages],
  );
  const messageImages = useMemo(
    () => new Map(messages
      .filter((message) => message.messageType === "IMAGE")
      .map((message) => {
        const content = decodeWebMessagePayload(message.encryptedPayload);
        return [
          message.operationId,
          content.imageDataUrl && content.imageSizeBytes !== undefined
            ? {
              dataUrl: content.imageDataUrl,
              sizeBytes: content.imageSizeBytes,
            }
            : undefined,
        ] as const;
      })),
    [messages],
  );
  const displayedConversations = useMemo(() => conversations.map((conversation) => {
    const savedName = conversation.peerIdentityId
      ? savedContactNames[conversation.peerIdentityId.toLowerCase()]
      : undefined;
    return savedName ? { ...conversation, title: savedName } : conversation;
  }), [conversations, savedContactNames]);
  const selectedConversation = displayedConversations.find(
    (conversation) => conversation.conversationId === conversationId,
  );
  const imageGallery = useMemo<ImageViewerItem[]>(() => {
    if (!selectedConversation) return [];
    return messages.flatMap((message) => {
      const image = messageImages.get(message.operationId);
      if (!image || message.deletedForEveryone) return [];
      return [{
        operationId: message.operationId,
        messageId: message.messageId,
        src: image.dataUrl,
        createdAt: message.clientCreatedAt,
        senderName: message.isMine
          ? "Tú"
          : selectedConversation.title.trim()
            || selectedConversation.peerIdentityId
            || "Contacto",
      }];
    }).sort((left, right) => left.createdAt - right.createdAt);
  }, [messageImages, messages, selectedConversation]);
  const deviceRegistrationError = chatLoadError ?? realtimeError ?? "";
  const deviceWasRevoked = /dispositivo web está revocado/i.test(deviceRegistrationError);
  const conversationPreviews = useMemo(() => {
    const messagesByConversation = new Map<string, PersistedWebMessage[]>();
    for (const message of allMessages) {
      const conversationMessages = messagesByConversation.get(message.conversationId) ?? [];
      conversationMessages.push(message);
      messagesByConversation.set(message.conversationId, conversationMessages);
    }
    const previews = new Map<string, {
      latest: PersistedWebMessage;
      imageDataUrl?: string;
    }>();
    for (const [conversation, conversationMessages] of messagesByConversation) {
      const orderedMessages = conversationMessages.sort(
        (left, right) => left.clientCreatedAt - right.clientCreatedAt,
      );
      const latest = orderedMessages[orderedMessages.length - 1];
      if (!latest) continue;
      const { imageByCaption } = groupAdjacentImageCaptions(orderedMessages);
      const pairedImageId = imageByCaption.get(latest.operationId)?.operationId;
      const previewImage = pairedImageId
        ? orderedMessages.find((message) => message.operationId === pairedImageId)
        : latest.messageType === "IMAGE" && !latest.deletedForEveryone
          ? latest
          : undefined;
      const imageDataUrl = previewImage
        ? decodeWebMessagePayload(previewImage.encryptedPayload).imageDataUrl
        : undefined;
      previews.set(conversation, { latest, imageDataUrl });
    }
    return previews;
  }, [allMessages]);
  const visibleConversations = useMemo(() => {
    const query = conversationSearch.trim().toLocaleLowerCase();
    return displayedConversations.filter((conversation) => {
      if (conversationFilter === "direct" && conversation.kind !== "DIRECT") return false;
      if (conversationFilter === "group" && conversation.kind !== "GROUP") return false;
      if (!query) return true;
      const title = conversation.title.trim() || conversation.peerIdentityId || "Chat";
      const preview = conversationPreviews.get(conversation.conversationId)?.latest.text ?? "";
      return `${title} ${conversation.peerIdentityId ?? ""} ${preview}`
        .toLocaleLowerCase()
        .includes(query);
    });
  }, [conversationFilter, conversationSearch, conversationPreviews, displayedConversations]);
  const visibleMessages = useMemo(() => {
    const query = messageSearch.trim().toLocaleLowerCase();
    return messages.filter((message) => {
      if (imageCaptions.captionOperationIds.has(message.operationId)) return false;
      if (!query) return true;
      const caption = imageCaptions.captionByImage.get(message.operationId)?.text ?? "";
      return `${message.text} ${caption}`.toLocaleLowerCase().includes(query);
    });
  }, [imageCaptions, messageSearch, messages]);

  useEffect(() => {
    const handleContactNames = (event: Event) => {
      const update = (event as CustomEvent<{
        ownerIdentityId?: string;
        contacts?: Array<Pick<PersistedWebContactName, "contactIdentityId" | "localName">>;
      }>).detail;
      if (
        update?.ownerIdentityId !== identityId
        || !Array.isArray(update.contacts)
      ) return;
      setSavedContactNames(Object.fromEntries(update.contacts
        .filter(
          (contact): contact is Pick<
            PersistedWebContactName,
            "contactIdentityId" | "localName"
          > & { localName: string } => contact.localName !== null,
        )
        .map((contact) => [
          contact.contactIdentityId.toLowerCase(),
          contact.localName,
        ])));
      recordDiagnostic(
        `Se sincronizaron ${update.contacts.length} nombres guardados de contactos.`,
      );
    };
    window.addEventListener("jchat:contact-names-updated", handleContactNames);
    return () => window.removeEventListener(
      "jchat:contact-names-updated",
      handleContactNames,
    );
  }, [identityId, recordDiagnostic]);

  useEffect(() => {
    const realtime = getWebRealtimeClient();
    let active = true;
    if (identityConfigured === true) {
      void realtime.start().then(() => {
        if (active) {
          setRealtimeReady(true);
          setRealtimeError(null);
          recordDiagnostic("Conexión Realtime establecida.");
        }
      }).catch((error: unknown) => {
        if (!active) return;
        setRealtimeReady(false);
        realtime.close();
        const message = error instanceof Error
          ? error.message
          : "No se pudo conectar con Realtime.";
        setRealtimeError(message);
        setChatLoadError(message);
        recordDiagnostic(`Error al registrar o conectar Realtime: ${message}`);
      });
    } else {
      realtime.close();
    }
    const handleDeviceRevoked = () => {
      setRealtimeReady(false);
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
  }, [identityConfigured, recordDiagnostic, router]);

  useEffect(() => {
    let active = true;
    const loadDevices = async () => {
      setIdentityLoadError(null);
      setChatLoadError(null);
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
          setProfileAvatars({});
          setAndroidDevices([]);
          setTargetDeviceId("");
          setConversations([]);
          setAllMessages([]);
          setConversationId("");
          return;
        }

        if (typeof identity.identityId !== "string"
          || typeof identity.identityRef !== "string") {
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
          setProfileAvatars({});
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
        recordDiagnostic("Sesión Web y dispositivos autorizados cargados.");
      } catch (error) {
        if (!active) return;
        console.error("[JChat web] No se pudo cargar la identidad y sus dispositivos.", error);
        setIdentityConfigured(null);
        const message =
          error instanceof Error
            ? error.message
            : "No se pudo verificar la identidad del servidor.";
        setIdentityLoadError(message);
        setChatLoadError(message);
        recordDiagnostic(`Error al cargar identidad/dispositivos: ${message}`);
        setIdentityId("");
        setIdentityRef("");
        setProfileAvatars({});
        setAndroidDevices([]);
        setTargetDeviceId("");
      }
    };
    void loadDevices();
    return () => {
      active = false;
    };
  }, [recordDiagnostic]);

  useEffect(() => {
    messagesEndRef.current?.scrollIntoView({ block: "end" });
  }, [messages]);

  useEffect(() => {
    if (!identityId || !identityRef || identityConfigured !== true) return;
    let active = true;
    void (async () => {
      try {
        const realtime = getWebRealtimeClient();
        realtime.setIdentityRef(identityRef);
        await realtime.start();
        if (realtime.getIdentityId() !== identityId) {
          throw new Error("La identidad Realtime no coincide con la sesión web.");
        }
        const deviceId = realtime.getDeviceId();
        if (!deviceId) throw new Error("Realtime no identificó este navegador.");
        const scopeKey = `${identityId}:${deviceId}`;
        const cachedProfiles = await persistedProfiles(scopeKey);
        if (!active) return;
        setProfileAvatars(cachedProfiles.reduce<Record<string, string>>(
          (profileMap, profile) => {
            if (profile.avatarDataUrl) {
              profileMap[profile.identityId] = profile.avatarDataUrl;
            }
            return profileMap;
          },
          {},
        ));
        const ownProfile = cachedProfiles.find(
          (profile) => profile.identityId === identityId,
        );
        if (ownProfile?.avatarDataUrl) {
          setProfilePictureOverride({ sourceUser: user, value: ownProfile.avatarDataUrl });
          window.dispatchEvent(new CustomEvent("jchat:own-profile-updated", {
            detail: { picture: ownProfile.avatarDataUrl },
          }));
        }
        try {
          await realtime.requestProfileAvatarSync(
            identityRef,
            ownProfile?.avatarVersion ?? 0,
            ownProfile?.avatarManifestHash ?? "",
          );
        } catch (error) {
          console.warn("[JChat web] No se pudo solicitar la foto de perfil actual.", error);
          recordDiagnostic("No se pudo solicitar la foto propia al conectar Realtime.");
        }
        await refreshChats();
        if (active) {
          setChatLoadError(null);
          recordDiagnostic("Conversaciones locales cargadas desde IndexedDB.");
        }
      } catch (error) {
        if (!active) return;
        const message = error instanceof Error
          ? error.message
          : "No se pudieron cargar las conversaciones guardadas.";
        setChatLoadError(message);
        recordDiagnostic(`Error al cargar conversaciones: ${message}`);
      }
    })();
    return () => {
      active = false;
    };
  }, [identityId, identityRef, identityConfigured, refreshChats, recordDiagnostic, user]);

  useEffect(() => {
    const handleMessage = (event: Event) => {
      const delivery = (event as CustomEvent<{
        message_id: string;
        operation_id?: string;
        conversation_id?: string;
        sender_identity_id?: string;
        sender_device_id?: string;
        encrypted_payload: string;
        client_created_at?: number;
      }>).detail;
      if (!delivery?.conversation_id || !delivery.sender_identity_id) return;
      try {
        const content = decodeWebMessagePayload(delivery.encrypted_payload);
        const operationId = delivery.operation_id || delivery.message_id;
        const isMine = delivery.sender_identity_id === identityId;
        setAllMessages((current) => {
          if (current.some((message) => message.operationId === operationId)) return current;
          return [...current, {
            scopeKey: `${identityId}:${getWebRealtimeClient().getDeviceId() ?? "unknown"}`,
            messageId: delivery.message_id,
            operationId,
            conversationId: delivery.conversation_id!,
            senderIdentityId: delivery.sender_identity_id!,
            senderDeviceId: delivery.sender_device_id,
            messageType: content.messageType,
            encryptedPayload: delivery.encrypted_payload,
            text: content.text,
            clientCreatedAt: delivery.client_created_at ?? Date.now(),
            deliveryState: "DELIVERED",
            isMine,
          }];
        });
        if (!isMine && delivery.sender_device_id) {
          getWebRealtimeClient().markRead(
            delivery.message_id,
            delivery.sender_identity_id,
            delivery.sender_device_id,
            operationId,
          );
        }
        void refreshChats().catch((error: unknown) => {
          const message = error instanceof Error ? error.message : "No se pudieron actualizar los chats.";
          setChatLoadError(message);
          recordDiagnostic(`Error al actualizar conversaciones: ${message}`);
        });
      } catch (error) {
        console.error("[JChat web] No se pudo mostrar el mensaje recibido.", error);
      }
    };
    window.addEventListener("jchat:realtime-message", handleMessage);
    return () => window.removeEventListener("jchat:realtime-message", handleMessage);
  }, [identityId, recordDiagnostic, refreshChats]);

  useEffect(() => {
    const handleProfileName = (event: Event) => {
      const update = (event as CustomEvent<{
        owner_identity_id?: string;
        owner_identity_ref?: string;
        owner_user_id?: string;
        username?: string;
        updated_at?: number;
      }>).detail;
      if (
        !identityId
        || !update?.owner_identity_id
        || !update.owner_identity_ref
        || !update.owner_user_id
        || !update.username
        || typeof update.updated_at !== "number"
      ) return;
      const realtime = getWebRealtimeClient();
      const deviceId = realtime.getDeviceId();
      if (!deviceId) return;
      const scopeKey = `${identityId}:${deviceId}`;
      void (async () => {
        const current = await persistedProfile(scopeKey, update.owner_identity_id!);
        if ((current?.usernameUpdatedAt ?? 0) > update.updated_at!) return;
        await putPersistedProfile({
          ...current,
          scopeKey,
          identityId: update.owner_identity_id!,
          identityRef: update.owner_identity_ref!,
          userId: update.owner_user_id!,
          username: update.username!,
          usernameUpdatedAt: update.updated_at!,
        });

        if (update.owner_identity_id === identityId) {
          setProfileUsernameOverride({ sourceUser: user, value: update.username! });
          window.dispatchEvent(new CustomEvent("jchat:own-profile-updated", {
            detail: { username: update.username },
          }));
          return;
        }

        const storedConversations = await persistedConversations(scopeKey);
        const changed = storedConversations.filter((conversation) =>
          conversation.kind === "DIRECT"
          && conversation.peerIdentityId === update.owner_identity_id);
        await Promise.all(changed.map((conversation) =>
          putPersistedConversation({ ...conversation, title: `~ ${update.username}` })));
        setConversations((currentConversations) => currentConversations.map((conversation) =>
          conversation.kind === "DIRECT"
            && conversation.peerIdentityId === update.owner_identity_id
            ? { ...conversation, title: `~ ${update.username}` }
            : conversation));
        recordDiagnostic(`Nombre de contacto actualizado por Realtime: ~ ${update.username}.`);
      })().catch((error: unknown) => {
        console.error("[JChat web] No se pudo aplicar el nombre recibido.", error);
        recordDiagnostic("No se pudo guardar el nombre de perfil recibido.");
      });
    };
    const handleProfileAvatar = (event: Event) => {
      const update = (event as CustomEvent<{
        ownerIdentityId?: string;
        avatarDataUrl?: string | null;
      }>).detail;
      if (!update?.ownerIdentityId || update.avatarDataUrl === undefined) return;
      setProfileAvatars((current) => {
        const next = { ...current };
        if (update.avatarDataUrl) next[update.ownerIdentityId!] = update.avatarDataUrl;
        else delete next[update.ownerIdentityId!];
        return next;
      });
      if (update.ownerIdentityId === identityId) {
        const picture = update.avatarDataUrl ?? user.picture ?? null;
        setProfilePictureOverride({ sourceUser: user, value: picture });
        window.dispatchEvent(new CustomEvent("jchat:own-profile-updated", {
          detail: { picture },
        }));
      }
      recordDiagnostic(
        update.avatarDataUrl
          ? "Foto de perfil verificada y sincronizada por Realtime."
          : "Se sincronizó la eliminación de la foto de perfil.",
      );
    };
    window.addEventListener("jchat:profile-name-updated", handleProfileName);
    window.addEventListener("jchat:profile-avatar-updated", handleProfileAvatar);
    return () => {
      window.removeEventListener("jchat:profile-name-updated", handleProfileName);
      window.removeEventListener("jchat:profile-avatar-updated", handleProfileAvatar);
    };
  }, [identityId, recordDiagnostic, user]);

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
      recordDiagnostic(
        `Transferencia iniciada: ${detail?.transferId ?? "sin ID"}; ${detail?.totalBlocks ?? 0} bloques.`,
      );
    };
    const handleTransferProgress = (event: Event) => {
      const detail = (event as CustomEvent<{
        blockIndex?: number;
        totalBlocks?: number;
        stage?: string;
        snapshotId?: string;
        transferId?: string;
      }>).detail;
      if (detail?.stage === "offer_received") {
        setHistoryTransferStatus(
          `Oferta del snapshot recibida: ${detail.totalBlocks ?? 0} bloque(s); verificando firma.`,
        );
        recordDiagnostic(
          `Oferta firmada recibida; snapshot ${detail.snapshotId ?? "sin ID"} con ${detail.totalBlocks ?? 0} bloque(s).`,
        );
        return;
      }
      if (detail?.stage === "block_received"
        && detail.blockIndex !== undefined
        && detail.totalBlocks !== undefined) {
        setHistoryTransferStatus(
          `Bloque ${detail.blockIndex + 1}/${detail.totalBlocks} recibido; validando.`,
        );
        recordDiagnostic(
          `Bloque ${detail.blockIndex + 1}/${detail.totalBlocks} recibido desde Realtime; validando transferencia ${detail.transferId ?? "sin ID"}.`,
        );
        return;
      }
      if (detail?.stage === "block_validated"
        || detail?.stage === "block_signature_verified"
        || detail?.stage === "block_integrity_verified") {
        const stageMessage = detail.stage === "block_validated"
          ? "pertenencia a transferencia validada"
          : detail.stage === "block_signature_verified"
            ? "firma Ed25519 verificada"
            : "hash SHA-256 verificado";
        recordDiagnostic(
          `Bloque ${detail.blockIndex !== undefined ? detail.blockIndex + 1 : "?"}: ${stageMessage}.`,
        );
        return;
      }
      if (detail?.stage === "block_persisted"
        && detail.blockIndex !== undefined
        && detail.totalBlocks !== undefined) {
        setHistoryTransferStatus(
          `Bloque ${detail.blockIndex + 1}/${detail.totalBlocks} persistido; enviando ACK firmado.`,
        );
        recordDiagnostic(
          `Bloque ${detail.blockIndex + 1}/${detail.totalBlocks} persistido en IndexedDB; enviando ACK firmado.`,
        );
        return;
      }
      if (detail?.stage === "ack_sent"
        && detail.blockIndex !== undefined
        && detail.totalBlocks !== undefined) {
        setHistoryTransferStatus(
          `ACK enviado para bloque ${detail.blockIndex + 1}/${detail.totalBlocks}; esperando confirmación de Android.`,
        );
        recordDiagnostic(
          `ACK firmado del bloque ${detail.blockIndex + 1}/${detail.totalBlocks} enviado a Realtime.`,
        );
        return;
      }
      if (detail?.blockIndex !== undefined && detail.totalBlocks !== undefined) {
        setHistoryTransferStatus(
          `Recibiendo historial: ${detail.blockIndex + 1}/${detail.totalBlocks}`,
        );
        recordDiagnostic(`Bloque persistido ${detail.blockIndex + 1}/${detail.totalBlocks}.`);
      }
    };
    const handleTransferComplete = async () => {
      setHistoryTransferStatus("Historial importado y guardado en este navegador.");
      setHistoryTransferBusy(false);
      setHistoryTransferId(null);
      try {
        await refreshChats();
        recordDiagnostic("Snapshot completado y conversaciones recargadas.");
      } catch (error) {
        console.error("[JChat web] No se pudo recargar el historial importado.", error);
        const message = error instanceof Error
          ? error.message
          : "No se pudo actualizar la vista.";
        setChatLoadError(message);
        setHistoryTransferStatus("El historial se guardó, pero no se pudo actualizar la vista.");
        recordDiagnostic(`Snapshot guardado; fallo al recargar la vista: ${message}`);
      }
    };
    const handleTransferError = (event: Event) => {
      const detail = (event as CustomEvent<{
        message?: string;
        transferId?: string;
        blockIndex?: number;
      }>).detail;
      const message = detail?.message ?? "Falló la transferencia del historial.";
      setHistoryTransferStatus(message);
      setHistoryTransferBusy(false);
      recordDiagnostic(
        `Error de transferencia${detail?.transferId ? ` ${detail.transferId}` : ""}${detail?.blockIndex !== undefined ? `, bloque ${detail.blockIndex + 1}` : ""}: ${message}`,
      );
    };
    const handleTransferCancelled = () => {
      setHistoryTransferStatus("La transferencia de historial fue cancelada.");
      setHistoryTransferBusy(false);
      setHistoryTransferId(null);
      recordDiagnostic("Transferencia cancelada.");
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
  }, [recordDiagnostic, refreshChats]);

  const requestHistoryTransfer = useCallback(async () => {
    if (!targetDeviceId) return;
    setHistoryTransferBusy(true);
    setHistoryTransferStatus("Solicitando el historial al dispositivo Android...");
    recordDiagnostic(`Solicitud enviada al dispositivo Android ${targetDeviceId}.`);
    try {
      const transferId = await getWebRealtimeClient().requestHistoryTransfer(targetDeviceId);
      setHistoryTransferId(transferId);
      recordDiagnostic(`Solicitud aceptada por Realtime; transferencia ${transferId}.`);
    } catch (error) {
      setHistoryTransferBusy(false);
      const message = error instanceof Error
        ? error.message
        : "No se pudo solicitar el historial.";
      setHistoryTransferStatus(message);
      recordDiagnostic(`No se pudo solicitar el historial: ${message}`);
    }
  }, [recordDiagnostic, targetDeviceId]);

  useEffect(() => {
    if (!realtimeReady || identityConfigured !== true || !identityId || !targetDeviceId) return;
    const requestKey = `${identityId}:${getWebRealtimeClient().getDeviceId() ?? ""}:${targetDeviceId}`;
    if (automaticHistoryRequestKey.current === requestKey) return;
    automaticHistoryRequestKey.current = requestKey;
    void (async () => {
      try {
        const webDeviceId = getWebRealtimeClient().getDeviceId();
        if (!webDeviceId) throw new Error("Realtime no identificó este navegador.");
        const scopeKey = `${identityId}:${webDeviceId}`;
        if (await hasCompletedHistoryTransfer(scopeKey)) {
          setHistoryTransferBusy(false);
          recordDiagnostic("La importación inicial ya se completó; se conserva el historial local.");
          return;
        }
        const activeTransfers = await activeHistoryTransfers(scopeKey);
        if (activeTransfers.length > 0) {
          setHistoryTransferBusy(true);
          setHistoryTransferId(activeTransfers[0].transferId);
          setHistoryTransferStatus("Reanudando automáticamente la importación pendiente...");
          recordDiagnostic("Se encontró una transferencia pendiente; Realtime la reanudará automáticamente.");
          return;
        }
        recordDiagnostic("Iniciando automáticamente la importación inicial del historial.");
        await requestHistoryTransfer();
      } catch (error) {
        setHistoryTransferBusy(false);
        const message = error instanceof Error
          ? error.message
          : "No se pudo comprobar el estado de la importación automática.";
        recordDiagnostic(`No se pudo iniciar automáticamente la importación: ${message}`);
      }
    })();
  }, [
    identityConfigured,
    identityId,
    realtimeReady,
    recordDiagnostic,
    requestHistoryTransfer,
    targetDeviceId,
  ]);

  const rebindRevokedDevice = async () => {
    if (deviceRebindBusy || !deviceWasRevoked) return;
    const confirmed = window.confirm(
      "Este navegador fue revocado. ¿Quieres vincularlo de nuevo con una clave nueva? " +
        "Los datos locales asociados al dispositivo anterior no se borrarán, pero el historial " +
        "deberá importarse de nuevo en el dispositivo recién vinculado.",
    );
    if (!confirmed) return;

    setDeviceRebindBusy(true);
    setRealtimeError(null);
    setChatLoadError(null);
    recordDiagnostic("Se solicitó volver a vincular el navegador con una clave nueva.");
    try {
      const realtime = getWebRealtimeClient();
      await realtime.rebindRevokedDevice();
      setRealtimeReady(true);
      await refreshChats();
      recordDiagnostic(
        `Navegador vinculado con una clave nueva. Dispositivo ${realtime.getDeviceId() ?? "desconocido"}.`,
      );
    } catch (error) {
      const message = error instanceof Error
        ? error.message
        : "No se pudo volver a vincular este navegador.";
      setRealtimeError(message);
      setChatLoadError(message);
      recordDiagnostic(`Falló el nuevo vínculo Web: ${message}`);
    } finally {
      setDeviceRebindBusy(false);
    }
  };

  const retryRealtimeConnection = async () => {
    if (deviceRebindBusy) return;
    setDeviceRebindBusy(true);
    setRealtimeError(null);
    setChatLoadError(null);
    recordDiagnostic("Se reintentó el registro y la conexión Realtime con la clave actual.");
    try {
      const realtime = getWebRealtimeClient();
      realtime.close();
      await realtime.start();
      setRealtimeReady(true);
      await refreshChats();
      recordDiagnostic(`Realtime conectado con el dispositivo ${realtime.getDeviceId() ?? "desconocido"}.`);
    } catch (error) {
      const message = error instanceof Error
        ? error.message
        : "No se pudo restablecer la conexión Realtime.";
      setRealtimeError(message);
      setChatLoadError(message);
      recordDiagnostic(`Falló el reintento de Realtime: ${message}`);
    } finally {
      setDeviceRebindBusy(false);
    }
  };

  const cancelHistoryTransfer = async () => {
    if (!historyTransferId) return;
    try {
      await getWebRealtimeClient().cancelHistoryTransfer(historyTransferId);
      recordDiagnostic(`Solicitud de cancelación enviada para ${historyTransferId}.`);
    } catch (error) {
      const message = error instanceof Error
        ? error.message
        : "No se pudo cancelar la transferencia.";
      setHistoryTransferStatus(message);
      recordDiagnostic(`No se pudo cancelar la transferencia: ${message}`);
    }
  };

  const sendDraft = async () => {
    if (!identityId || !selectedConversation?.peerIdentityId
      || !selectedConversation.peerDeviceId || !draft.trim() || !conversationId) return;
    const realtime = getWebRealtimeClient();
    const text = draft.trim();
    setSendError(null);
    try {
      const operation = await realtime.queueText(
        selectedConversation.peerIdentityId,
        selectedConversation.peerDeviceId,
        conversationId,
        text,
      );
      if (!operation) return;
      setAllMessages((current) => [...current, {
        scopeKey: `${identityId}:${realtime.getDeviceId() ?? "unknown"}`,
        messageId: operation.messageId,
        operationId: operation.operationId,
        conversationId,
        senderIdentityId: identityId,
        recipientIdentityId: selectedConversation.peerIdentityId,
        recipientDeviceId: selectedConversation.peerDeviceId,
        messageType: "TEXT",
        encryptedPayload: operation.encryptedPayload,
        text,
        clientCreatedAt: operation.clientCreatedAt,
        senderSequence: operation.senderSequence,
        deliveryState: "PENDING",
        isMine: true,
      }]);
      setDraft("");
    } catch (error) {
      console.error("[JChat web] No se pudo guardar el mensaje pendiente.", error);
      setSendError("No se pudo guardar el mensaje localmente. Inténtalo de nuevo.");
    }
  };

  const copyTransferDiagnostics = async () => {
    const text = transferDiagnostics.length > 0
      ? transferDiagnostics.join("\n")
      : "No hay eventos de transferencia en esta sesión.";
    try {
      await navigator.clipboard.writeText(text);
      setDiagnosticCopied(true);
      window.setTimeout(() => setDiagnosticCopied(false), 1_500);
    } catch (error) {
      console.error("[JChat web] No se pudo copiar el diagnóstico.", error);
      setSendError("No se pudo copiar el diagnóstico desde este navegador.");
    }
  };

  const displayName = getDisplayName(profileUsername, user.correo);
  const initials = getInitials(displayName);
  const isAdmin = user.roles.includes("ROLE_ADMIN");

  return (
    <div className="flex h-[100dvh] min-h-[480px] overflow-hidden bg-[#f0f2f5] text-slate-900 dark:bg-[#0b141a] dark:text-[#e9edef]">
      <aside className="hidden w-[62px] shrink-0 flex-col items-center border-r border-slate-200 bg-white py-3 dark:border-[#26343b] dark:bg-[#1f2c33] sm:flex">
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
            {profilePicture
              ? (
                <Image
                  alt={displayName}
                  className="size-9 rounded-full object-cover"
                  height={36}
                  src={profilePicture}
                  unoptimized
                  width={36}
                />
              )
              : initials}
          </div>
          <LogoutButton className="flex size-9 items-center justify-center rounded-full text-slate-500 transition hover:bg-slate-100 hover:text-slate-900 disabled:opacity-60 dark:text-[#aebac1] dark:hover:bg-[#374248] dark:hover:text-white" />
        </div>
      </aside>

      <div className="flex min-w-0 flex-1">
        <section
          aria-label="Conversaciones"
          className={`${mobileChatOpen ? "hidden" : "flex"} w-full min-w-0 flex-col border-r border-slate-200 bg-white sm:flex sm:w-[360px] sm:shrink-0 lg:w-[420px] dark:border-[#26343b] dark:bg-[#111b21]`}
        >
          <header className="flex h-[68px] shrink-0 items-center justify-between px-5">
            <Link
              aria-label="JChat, chats"
              className="flex items-center gap-3"
              href="/"
            >
              <Image
                alt="JChat"
                className="size-9 rounded-lg"
                height={36}
                src="/img/logo.png"
                width={36}
              />
              <span className="text-xl font-semibold tracking-tight text-slate-900 dark:text-[#e9edef]">
                JChat
              </span>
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
              <button
                aria-label="Más opciones"
                className="flex size-9 items-center justify-center rounded-full text-slate-500 transition hover:bg-slate-100 dark:text-[#aebac1] dark:hover:bg-[#202c33]"
                type="button"
              >
                <Icon name="more" className="size-5" />
              </button>
            </div>
          </header>

          <div className="space-y-3 px-4 pb-3">
            <label className="flex h-10 items-center gap-3 rounded-lg bg-slate-100 px-3 text-slate-500 focus-within:ring-1 focus-within:ring-emerald-500 dark:bg-[#202c33] dark:text-[#8696a0]">
              <Search aria-hidden="true" className="size-[18px] shrink-0" />
              <input
                aria-label="Buscar conversaciones"
                className="min-w-0 flex-1 bg-transparent text-[13px] text-slate-800 outline-none placeholder:text-slate-500 dark:text-[#e9edef] dark:placeholder:text-[#8696a0]"
                onChange={(event) => setConversationSearch(event.target.value)}
                placeholder="Buscar o iniciar un chat"
                type="search"
                value={conversationSearch}
              />
            </label>
            <div aria-label="Filtrar conversaciones" className="hide-scrollbar flex gap-2 overflow-x-auto">
              {([
                ["all", "Todos"],
                ["direct", "Personas"],
                ["group", "Grupos"],
              ] as const).map(([filter, label]) => (
                <button
                  aria-pressed={conversationFilter === filter}
                  className={`shrink-0 rounded-full border px-3 py-1.5 text-xs transition ${
                    conversationFilter === filter
                      ? "border-emerald-200 bg-emerald-50 font-medium text-emerald-800 dark:border-[#005c4b] dark:bg-[#005c4b] dark:text-[#d9fdd3]"
                      : "border-slate-200 text-slate-600 hover:bg-slate-50 dark:border-[#374248] dark:text-[#aebac1] dark:hover:bg-[#202c33]"
                  }`}
                  key={filter}
                  onClick={() => setConversationFilter(filter)}
                  type="button"
                >
                  {label}
                </button>
              ))}
            </div>
          </div>

          {(chatLoadError || identityLoadError || realtimeError) && (
            <div
              className="mx-3 mb-2 rounded-lg border border-red-300 bg-red-50 px-3 py-2 text-xs text-red-900 dark:border-red-900 dark:bg-red-950/40 dark:text-red-100"
              role="alert"
            >
              No se pudieron cargar los chats: {chatLoadError ?? identityLoadError ?? realtimeError}
              {deviceWasRevoked && (
                <button
                  className="mt-2 block rounded-md border border-red-400 px-2.5 py-1.5 font-medium transition hover:bg-red-100 disabled:opacity-50 dark:border-red-700 dark:hover:bg-red-950"
                  disabled={deviceRebindBusy}
                  onClick={() => void rebindRevokedDevice()}
                  type="button"
                >
                  {deviceRebindBusy ? "Vinculando navegador…" : "Volver a vincular navegador"}
                </button>
              )}
              {!deviceWasRevoked && /HTTP 403/i.test(deviceRegistrationError) && (
                <button
                  className="mt-2 block rounded-md border border-red-400 px-2.5 py-1.5 font-medium transition hover:bg-red-100 disabled:opacity-50 dark:border-red-700 dark:hover:bg-red-950"
                  disabled={deviceRebindBusy}
                  onClick={() => void retryRealtimeConnection()}
                  type="button"
                >
                  {deviceRebindBusy ? "Reintentando conexión…" : "Reintentar registro y conexión"}
                </button>
              )}
            </div>
          )}

          <div className="min-h-0 flex-1 overflow-y-auto border-t border-slate-200 dark:border-[#26343b]">
            {visibleConversations.map((conversation) => {
              const latestPreview = conversationPreviews.get(conversation.conversationId);
              const latest = latestPreview?.latest;
              const title = conversation.title.trim() || conversation.peerIdentityId || "Chat";
              const activityAt = latest?.clientCreatedAt ?? conversation.lastActivityAt;
              return (
                <button
                  aria-current={conversationId === conversation.conversationId ? "true" : undefined}
                  className={`flex w-full items-center gap-3 border-b border-slate-100 px-4 py-3 text-left transition dark:border-[#26343b] ${
                    conversationId === conversation.conversationId
                      ? "bg-slate-100 dark:bg-[#2a3942]"
                      : "hover:bg-slate-50 dark:hover:bg-[#20252a]"
                  }`}
                  key={conversation.conversationId}
                  onClick={() => {
                    setConversationId(conversation.conversationId);
                    setMobileChatOpen(true);
                  }}
                  type="button"
                >
                  <span className="flex size-12 shrink-0 items-center justify-center overflow-hidden rounded-full bg-emerald-100 text-sm font-semibold text-emerald-800 dark:bg-[#374248] dark:text-[#d9fdd3]">
                    {conversation.peerIdentityId && profileAvatars[conversation.peerIdentityId]
                      ? (
                        <Image
                          alt={title}
                          className="size-full object-cover"
                          height={48}
                          src={profileAvatars[conversation.peerIdentityId]}
                          unoptimized
                          width={48}
                        />
                      )
                      : getInitials(title)}
                  </span>
                  <span className="min-w-0 flex-1">
                    <span className="flex items-center justify-between gap-2">
                      <span className="block truncate text-sm font-medium text-slate-900 dark:text-[#e9edef]">
                        {title}
                      </span>
                      <span className="shrink-0 text-[10px] text-slate-500 dark:text-[#8696a0]">
                        {formatConversationTime(activityAt)}
                      </span>
                    </span>
                    <span className="mt-1 flex h-6 min-w-0 items-center gap-1">
                      {latestPreview?.imageDataUrl && (
                        <Image
                          alt=""
                          className="size-6 shrink-0 rounded-sm object-cover"
                          height={24}
                          src={latestPreview.imageDataUrl}
                          unoptimized
                          width={24}
                        />
                      )}
                      {latest?.isMine && (
                        <CheckCheck aria-label="Enviado" className="size-3.5 shrink-0 text-sky-500" />
                      )}
                      <span className="block truncate text-xs text-slate-500 dark:text-[#8696a0]">
                        {latest?.text ?? (conversation.kind === "GROUP" ? "Grupo" : "Inicia una conversación")}
                      </span>
                    </span>
                  </span>
                </button>
              );
            })}
            {visibleConversations.length === 0 && (
              <p className="px-5 py-10 text-center text-sm text-slate-500 dark:text-[#8696a0]">
                {conversationSearch ? "No se encontraron conversaciones." : "Aún no hay conversaciones."}
              </p>
            )}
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
          className={`${mobileChatOpen ? "flex" : "hidden"} relative min-w-0 flex-1 flex-col overflow-hidden bg-[#f0f2f5] sm:flex dark:bg-[#0b141a]`}
        >
          <div className="chat-wallpaper pointer-events-none absolute inset-0" />
          <header className="relative z-10 flex h-[54px] shrink-0 items-center justify-between border-b border-slate-200 bg-white px-3 dark:border-[#26343b] dark:bg-[#202c33] sm:px-3">
            <div className="flex min-w-0 items-center gap-2 sm:gap-3">
              <button
                aria-label="Volver a conversaciones"
                className="flex size-9 shrink-0 items-center justify-center rounded-full text-slate-600 hover:bg-slate-100 dark:text-[#aebac1] dark:hover:bg-[#374248] sm:hidden"
                onClick={() => setMobileChatOpen(false)}
                type="button"
              >
                <ArrowLeft aria-hidden="true" className="size-5" />
              </button>
              <span className="flex size-9 shrink-0 items-center justify-center overflow-hidden rounded-full bg-emerald-100 text-sm font-semibold text-emerald-800 dark:bg-[#374248] dark:text-[#d9fdd3]">
                {selectedConversation
                  ? selectedConversation.peerIdentityId &&
                    profileAvatars[selectedConversation.peerIdentityId]
                    ? (
                      <Image
                        alt={selectedConversation.title}
                        className="size-full object-cover"
                        height={36}
                        src={profileAvatars[selectedConversation.peerIdentityId]}
                        unoptimized
                        width={36}
                      />
                    )
                    : getInitials(
                      selectedConversation.title.trim()
                        || selectedConversation.peerIdentityId
                        || "Chat",
                    )
                  : <MessageCircleMore aria-hidden="true" className="size-5" />}
              </span>
              <div className="min-w-0">
                <h2 className="truncate text-sm font-semibold leading-4 text-slate-900 dark:text-[#e9edef]">
                  {selectedConversation?.title.trim()
                    || selectedConversation?.peerIdentityId
                    || "Selecciona un chat"}
                </h2>
                <p className="mt-0.5 truncate text-[11px] leading-3 text-slate-500 dark:text-[#8696a0]">
                  {selectedConversation?.kind === "GROUP"
                    ? `${selectedConversation.members?.length ?? 0} participantes`
                    : selectedConversation ? "Chat individual" : "Tus conversaciones"}
                </p>
              </div>
            </div>
            <div className="flex shrink-0 items-center gap-1 sm:gap-2">
              <button
                aria-label="Videollamada no disponible"
                className="hidden size-9 items-center justify-center rounded-full text-slate-700 dark:text-[#e9edef] sm:flex"
                disabled
                title="Videollamadas no disponibles en Web"
                type="button"
              >
                <Video aria-hidden="true" className="size-[18px]" />
              </button>
              <button
                aria-label="Llamada no disponible"
                className="hidden size-9 items-center justify-center rounded-full text-slate-700 dark:text-[#e9edef] sm:flex"
                disabled
                title="Llamadas no disponibles en Web"
                type="button"
              >
                <Phone aria-hidden="true" className="size-[18px]" />
              </button>
              <button
                aria-label={messageSearchOpen ? "Cerrar búsqueda de mensajes" : "Buscar mensajes"}
                className={`flex size-9 items-center justify-center rounded-full transition hover:bg-slate-100 dark:hover:bg-[#374248] ${messageSearchOpen ? "text-emerald-700 dark:text-[#00a884]" : "text-slate-700 dark:text-[#e9edef]"}`}
                onClick={() => {
                  setMessageSearchOpen((open) => !open);
                  setMessageSearch("");
                }}
                title="Buscar mensajes"
                type="button"
              >
                <Search aria-hidden="true" className="size-[18px]" />
              </button>
              <button
                aria-label="Más opciones de conversación"
                aria-expanded={conversationToolsOpen}
                className="flex size-9 items-center justify-center rounded-full text-slate-700 transition hover:bg-slate-100 dark:text-[#e9edef] dark:hover:bg-[#374248]"
                onClick={() => setConversationToolsOpen((open) => !open)}
                title="Más opciones"
                type="button"
              >
                <MoreVertical aria-hidden="true" className="size-[18px]" />
              </button>
              {conversationToolsOpen && (
                <div className="absolute right-3 top-14 z-30 w-64 space-y-2 rounded-xl border border-slate-200 bg-white p-3 shadow-xl dark:border-[#374248] dark:bg-[#233138]">
                  {androidDevices.length > 1 && (
                    <select
                      aria-label="Dispositivo Android"
                      className="w-full rounded-lg border border-slate-200 bg-white px-3 py-2 text-xs dark:border-[#374248] dark:bg-[#111b21] dark:text-[#e9edef]"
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
                    className="w-full rounded-lg px-3 py-2 text-left text-xs font-medium text-slate-700 hover:bg-slate-100 dark:text-[#d1d7db] dark:hover:bg-[#2a3942]"
                    onClick={() => void copyTransferDiagnostics()}
                    type="button"
                  >
                    {diagnosticCopied ? "Proceso copiado" : "Copiar proceso de transferencia"}
                  </button>
                  <button
                    className="w-full rounded-lg px-3 py-2 text-left text-xs font-medium text-slate-700 hover:bg-slate-100 disabled:opacity-50 dark:text-[#d1d7db] dark:hover:bg-[#2a3942]"
                    disabled={!identityId || !targetDeviceId || historyTransferBusy}
                    onClick={() => {
                      setConversationToolsOpen(false);
                      void requestHistoryTransfer();
                    }}
                    type="button"
                  >
                    Importar historial
                  </button>
                  {historyTransferBusy && historyTransferId && (
                <button
                  className="w-full rounded-lg px-3 py-2 text-left text-xs font-medium text-red-700 hover:bg-red-50 dark:text-red-300 dark:hover:bg-red-950/30"
                  onClick={cancelHistoryTransfer}
                  type="button"
                >
                  Cancelar
                </button>
              )}
                </div>
              )}
            </div>
          </header>
          <div className="relative z-10 flex min-h-0 flex-1 flex-col">
            {messageSearchOpen && (
              <label className="relative z-10 flex shrink-0 items-center gap-3 border-b border-slate-200 bg-white px-5 py-2 dark:border-[#26343b] dark:bg-[#202c33]">
                <Search aria-hidden="true" className="size-4 text-slate-500 dark:text-[#8696a0]" />
                <input
                  aria-label="Buscar en esta conversación"
                  className="min-w-0 flex-1 bg-transparent py-1 text-sm outline-none placeholder:text-slate-500 dark:text-[#e9edef] dark:placeholder:text-[#8696a0]"
                  onChange={(event) => setMessageSearch(event.target.value)}
                  placeholder="Buscar en esta conversación"
                  type="search"
                  value={messageSearch}
                />
              </label>
            )}
            <div className="min-h-0 flex-1 overflow-y-auto px-3 py-3 sm:px-8 sm:py-4">
              {selectedConversation && (
                <div className="mx-auto flex w-full max-w-[1300px] flex-col gap-1.5">
                  {visibleMessages.map((message, index) => {
                    const image = message.messageType === "IMAGE"
                      ? messageImages.get(message.operationId)
                      : undefined;
                    const imageCaption = imageCaptions.captionByImage.get(message.operationId)?.text;
                    const previousMessage = visibleMessages[index - 1];
                    const startsNewDay = !previousMessage
                      || new Date(previousMessage.clientCreatedAt).toDateString()
                        !== new Date(message.clientCreatedAt).toDateString();
                    return (
                      <div className="flex flex-col" key={message.operationId}>
                        {startsNewDay && (
                          <div className="my-3 flex justify-center">
                            <span className="rounded-lg bg-white/80 px-3 py-1 text-[11px] capitalize text-slate-600 shadow-sm dark:bg-[#182229]/90 dark:text-[#c5cdd1]">
                              {formatMessageDay(message.clientCreatedAt)}
                            </span>
                          </div>
                        )}
                        <div className={`flex ${message.isMine ? "justify-end" : "justify-start"}`}>
                          <div
                            className={message.messageType === "IMAGE"
                              ? `relative max-w-[88%] overflow-hidden rounded-xl border-2 shadow-md sm:max-w-[75%] ${
                                message.isMine
                                  ? "border-emerald-500/70 bg-[#d9fdd3] dark:border-[#00a884]/70 dark:bg-[#005c4b]"
                                  : "border-slate-300/70 bg-white dark:border-[#374248] dark:bg-[#202c33]"
                              }`
                              : `flex max-w-[88%] items-end gap-3 rounded-2xl px-3.5 py-1.5 text-sm shadow-sm sm:max-w-[75%] ${
                                message.isMine
                                  ? "rounded-tr-md bg-[#d9fdd3] text-[#111b21] dark:bg-[#005c4b] dark:text-[#e9edef]"
                                  : "rounded-tl-md bg-white text-slate-900 dark:bg-[#202c33] dark:text-[#e9edef]"
                              }`}
                          >
                            {message.messageType === "IMAGE" ? (
                              image ? (
                                <div className="relative w-fit max-w-full">
                                  <button
                                    aria-label="Ampliar imagen"
                                    className="block cursor-zoom-in focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-white"
                                    onClick={() => setImageViewerOperationId(message.operationId)}
                                    type="button"
                                  >
                                    <Image
                                      alt="Imagen adjunta"
                                      className="block h-auto max-h-[360px] w-auto max-w-full object-contain"
                                      height={540}
                                      src={image.dataUrl}
                                      unoptimized
                                      width={720}
                                    />
                                  </button>
                                  <div className="absolute inset-x-0 bottom-0 flex items-center justify-between gap-3 bg-gradient-to-t from-black/80 via-black/45 to-transparent px-2.5 pb-2 pt-8 text-[11px] text-white">
                                    <a
                                      aria-label={`Descargar imagen, ${formatImageSize(image.sizeBytes)}`}
                                      className="inline-flex items-center gap-1.5 rounded px-1 py-0.5 font-medium transition hover:bg-black/25"
                                      download={`jchat-${message.messageId}.jpg`}
                                      href={image.dataUrl}
                                    >
                                      <Download aria-hidden="true" className="size-3.5" />
                                      <span>HD ({formatImageSize(image.sizeBytes)})</span>
                                    </a>
                                    <span className="flex shrink-0 items-center gap-1 whitespace-nowrap drop-shadow">
                                      {formatMessageTime(message.clientCreatedAt)}
                                      {message.isMine && (
                                        <CheckCheck
                                          aria-label={message.readAt ? "Leído" : "Enviado"}
                                          className={`size-3.5 ${message.readAt ? "text-sky-300" : ""}`}
                                        />
                                      )}
                                    </span>
                                  </div>
                                </div>
                              ) : (
                                <p className="px-2.5 py-2 text-sm text-slate-800 dark:text-[#e9edef]">
                                  No se pudo cargar la imagen.
                                </p>
                              )
                            ) : (
                              <p className="min-w-0 whitespace-pre-wrap break-words">{message.text}</p>
                            )}
                            {message.messageType === "IMAGE" && imageCaption && (
                              <p className="whitespace-pre-wrap break-words px-2.5 py-1.5 text-sm text-slate-900 dark:text-[#e9edef]">
                                {imageCaption}
                              </p>
                            )}
                            {!image && (
                              <span className={`flex shrink-0 items-center gap-1 self-end whitespace-nowrap text-[10px] ${message.isMine ? "text-slate-500 dark:text-[#aebac1]" : "text-slate-500 dark:text-[#8696a0]"}`}>
                                {formatMessageTime(message.clientCreatedAt)}
                                {message.isMine && (
                                  <CheckCheck
                                    aria-label={message.readAt ? "Leído" : "Enviado"}
                                    className={`size-3.5 ${message.readAt ? "text-sky-500" : ""}`}
                                  />
                                )}
                              </span>
                            )}
                          </div>
                        </div>
                      </div>
                    );
                  })}
                  <div ref={messagesEndRef} />
                </div>
              )}
              {selectedConversation && messageSearch && visibleMessages.length === 0 && (
                <p className="mx-auto mt-8 max-w-sm rounded-lg bg-white/80 px-4 py-3 text-center text-sm text-slate-600 dark:bg-[#202c33]/90 dark:text-[#aebac1]">
                  No se encontraron mensajes con ese texto.
                </p>
              )}
              {!selectedConversation && (
                <div className="mx-auto mt-12 max-w-sm rounded-xl bg-white/90 p-6 text-center shadow-sm dark:bg-[#202c33]/90">
                  <span className="mx-auto flex size-12 items-center justify-center rounded-full bg-emerald-100 text-emerald-800 dark:bg-[#005c4b] dark:text-[#d9fdd3]">
                    <MessageCircleMore aria-hidden="true" className="size-6" />
                  </span>
                  <p className="mt-4 text-base font-medium text-slate-800 dark:text-[#e9edef]">
                    Tus conversaciones, en un solo lugar
                  </p>
                  <p className="mt-1 text-sm text-slate-500 dark:text-[#8696a0]">
                    Selecciona un chat para empezar a conversar.
                  </p>
                </div>
              )}
            </div>
            {selectedConversation && (
              <form
                className="relative z-10 flex shrink-0 items-center gap-2 bg-transparent px-2 py-2 sm:px-2"
                onSubmit={(event) => {
                  event.preventDefault();
                  sendDraft();
                }}
              >
                <div className="flex min-h-11 min-w-0 flex-1 items-center gap-1 rounded-full bg-white px-2 dark:bg-[#202c33] sm:gap-2 sm:px-3">
                  <button
                    aria-label="Adjuntar archivo no disponible"
                    className="flex size-8 shrink-0 items-center justify-center rounded-full text-slate-600 dark:text-[#aebac1]"
                    disabled
                    title="Adjuntar archivos no disponible en Web"
                    type="button"
                  >
                    <Paperclip aria-hidden="true" className="size-[18px]" />
                  </button>
                  <button
                    aria-label="Emojis no disponibles"
                    className="hidden size-8 shrink-0 items-center justify-center rounded-full text-slate-600 dark:text-[#aebac1] sm:flex"
                    disabled
                    title="Emojis no disponibles todavía"
                    type="button"
                  >
                    <Smile aria-hidden="true" className="size-[18px]" />
                  </button>
                  <textarea
                    aria-label="Mensaje"
                    className="max-h-32 min-h-10 min-w-0 flex-1 resize-none bg-transparent px-1 py-2.5 text-sm outline-none placeholder:text-slate-500 disabled:cursor-not-allowed disabled:opacity-60 dark:text-[#e9edef] dark:placeholder:text-[#8696a0]"
                    placeholder="Escribe un mensaje"
                    rows={1}
                    value={draft}
                    onChange={(event) => setDraft(event.target.value)}
                    disabled={!selectedConversation.peerIdentityId || !selectedConversation.peerDeviceId}
                    onKeyDown={(event) => {
                      if (event.key === "Enter" && !event.shiftKey) {
                        event.preventDefault();
                        sendDraft();
                      }
                    }}
                  />
                  {draft.trim() ? (
                    <button
                      aria-label="Enviar mensaje"
                      className="flex size-9 shrink-0 items-center justify-center rounded-full bg-[#00a884] text-[#062e25] transition hover:bg-[#06cf9c] disabled:cursor-not-allowed disabled:opacity-50"
                      disabled={!identityId || !selectedConversation.peerIdentityId
                        || !selectedConversation.peerDeviceId}
                      type="submit"
                    >
                      <Icon name="send" className="size-4" />
                    </button>
                  ) : (
                    <button
                      aria-label="Grabar nota de voz no disponible"
                      className="flex size-8 shrink-0 items-center justify-center rounded-full text-slate-600 dark:text-[#aebac1]"
                      disabled
                      title="Notas de voz no disponibles en Web"
                      type="button"
                    >
                      <Mic aria-hidden="true" className="size-[18px]" />
                    </button>
                  )}
                </div>
              </form>
            )}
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
      {imageViewerOperationId && imageGallery.length > 0 && (
        <ImageViewer
          images={imageGallery}
          onClose={() => setImageViewerOperationId(null)}
          onSelect={setImageViewerOperationId}
          selectedOperationId={imageViewerOperationId}
        />
      )}
    </div>
  );
}
