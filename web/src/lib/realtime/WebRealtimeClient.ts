"use client";

import {
  markInboundOperationApplied,
  openRealtimeDatabase,
  activeHistoryTransfers,
  beginHistoryTransfer,
  discardHistoryTransfer,
  finalizeHistoryTransfer,
  historyTransfer,
  pendingInboundOperations,
  pendingWebOperations,
  persistedHistoryBlocks,
  persistedConversations,
  replacePersistedContactNames,
  persistedProfile,
  putPendingWebOperation,
  removePendingWebOperation,
  putPersistedConversation,
  putPersistedProfile,
  persistHistoryBlock,
  savePersistedMessage,
  saveInboundOperation,
  type PersistedHistoryTransfer,
  type PersistedWebConversation,
  type PersistedWebMessage,
  type PersistedWebContactName,
  type PersistedWebProfile,
  type PendingWebOperation,
} from "./WebOperationStore";
import {
  decodeWebMessagePayload,
  WEB_DELETED_MESSAGE_PLACEHOLDER,
} from "./WebMessagePayload";
import { readApiJson } from "../apiResponse";
import {
  ackSigningBytes,
  blockSigningBytes,
  cancelSigningBytes,
  completeSigningBytes,
  decodeBase64Url,
  encodeBase64Url,
  requestSigningBytes,
  resumeSigningBytes,
  sha256Hex,
  signDeviceOperation,
  startSigningBytes,
  verifyDeviceOperation,
} from "./HistoryTransferProtocol";
import {
  isProfileIdentityRef,
  isValidProfileAvatarManifest,
  isValidProfileAvatarPolicy,
  profileAvatarManifestHash,
  profileAvatarManifestSigningBytes,
  profileAvatarPolicySigningBytes,
  validateProfileAvatarImage,
  type ProfileAvatarManifest,
  type ProfileAvatarPolicy,
} from "./WebProfileProtocol";

type WebDeviceChallenge = {
  registered?: boolean;
  deviceId?: string;
  challengeId?: string;
  nonce?: string;
  expiresAt?: number;
  userId?: number;
  identityId?: string;
  sessionId?: string;
  serverId?: string;
};

type RealtimeToken = {
  accessToken?: string;
  expiresAt?: number;
  identityId?: string;
  deviceId?: string;
};

const STORE_NAME = "device-keys";
const KEY_NAME = "ed25519";
const WEB_DEVICE_REGISTER_REQUEST = "/api/identities/web-device/register/request";
const WEB_DEVICE_REGISTER_CONFIRM = "/api/identities/web-device/register/confirm";
const WEB_DEVICE_REALTIME_TOKEN = "/api/identities/web-device/realtime-token";
const PUBLIC_USERNAME_PATTERN = /^[a-zA-Z0-9_]{3,50}$/;
const UUID_PATTERN = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i;

type ProfileSyncRequest = {
  ownerIdentityRef: string;
};

type ProfileRealtimeFrame = Record<string, unknown> & {
  owner_identity_id?: string;
  owner_user_id?: string | null;
  owner_identity_ref?: string;
  manifest?: ProfileAvatarManifest;
  signature?: string;
  policy?: ProfileAvatarPolicy;
  policy_signature?: string;
};

type RealtimeProfileRoute = {
  identityId?: string;
  identityRef?: string;
  activeDevices?: Array<{
    deviceId?: string;
    signingPublicKey?: string;
  }>;
};

function bytesToDataUrl(bytes: Uint8Array): string {
  let binary = "";
  for (const byte of bytes) binary += String.fromCharCode(byte);
  return `data:image/jpeg;base64,${btoa(binary)}`;
}

function base64Url(bytes: ArrayBuffer | Uint8Array): string {
  const view = bytes instanceof Uint8Array ? bytes : new Uint8Array(bytes);
  let binary = "";
  for (const byte of view) binary += String.fromCharCode(byte);
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
}

async function openKeyDatabase(): Promise<IDBDatabase> {
  return openRealtimeDatabase();
}

async function loadKeyPair(): Promise<CryptoKeyPair | null> {
  const database = await openKeyDatabase();
  return new Promise((resolve, reject) => {
    const transaction = database.transaction(STORE_NAME, "readonly");
    const request = transaction.objectStore(STORE_NAME).get(KEY_NAME);
    request.onsuccess = () => resolve(request.result ?? null);
    request.onerror = () => reject(request.error ?? new Error("No se pudo leer la clave Web."));
    transaction.oncomplete = () => database.close();
    transaction.onerror = () => {
      database.close();
      reject(transaction.error ?? new Error("No se pudo leer la clave Web."));
    };
  });
}

async function saveKeyPair(keyPair: CryptoKeyPair): Promise<void> {
  const database = await openKeyDatabase();
  return new Promise((resolve, reject) => {
    const transaction = database.transaction(STORE_NAME, "readwrite");
    transaction.objectStore(STORE_NAME).put(keyPair, KEY_NAME);
    transaction.oncomplete = () => {
      database.close();
      resolve();
    };
    transaction.onerror = () => {
      database.close();
      reject(transaction.error ?? new Error("No se pudo guardar la clave Web."));
    };
  });
}

async function removeKeyPair(): Promise<void> {
  const database = await openKeyDatabase();
  return new Promise((resolve, reject) => {
    const transaction = database.transaction(STORE_NAME, "readwrite");
    transaction.objectStore(STORE_NAME).delete(KEY_NAME);
    transaction.oncomplete = () => {
      database.close();
      resolve();
    };
    transaction.onerror = () => {
      database.close();
      reject(transaction.error ?? new Error("No se pudo retirar la clave Web revocada."));
    };
    transaction.onabort = () => {
      database.close();
      reject(transaction.error ?? new Error("Se canceló la renovación de la clave Web."));
    };
  });
}

async function getEd25519KeyPair(): Promise<CryptoKeyPair> {
  const existing = await loadKeyPair();
  if (existing) return existing;
  if (!("subtle" in crypto) || typeof crypto.subtle.generateKey !== "function") {
    throw new Error("Este navegador no soporta claves Ed25519 para vincular JChat.");
  }
  let keyPair: CryptoKeyPair;
  try {
    keyPair = await crypto.subtle.generateKey(
      { name: "Ed25519" },
      false,
      ["sign", "verify"],
    ) as CryptoKeyPair;
  } catch {
    throw new Error("Tu navegador no soporta Ed25519 en WebCrypto.");
  }
  await saveKeyPair(keyPair);
  return keyPair;
}

async function publicKeyRaw(keyPair: CryptoKeyPair): Promise<string> {
  const raw = await crypto.subtle.exportKey("raw", keyPair.publicKey);
  return base64Url(raw);
}

export class WebRealtimeClient {
  private socket: WebSocket | null = null;
  private socketGeneration = 0;
  private tokenTimer: ReturnType<typeof setTimeout> | null = null;
  private reconnectTimer: ReturnType<typeof setTimeout> | null = null;
  private renewalPromise: Promise<RealtimeToken & { accessToken: string }> | null = null;
  private renewalController: AbortController | null = null;
  private renewalInProgress = false;
  private startPromise: Promise<void> | null = null;
  private reconnectAttempt = 0;
  private stopped = false;
  private deviceId: string | null = null;
  private identityId: string | null = null;
  private identityRef: string | null = null;
  private readonly profileSyncRequests = new Map<string, ProfileSyncRequest>();
  private readonly inFlightOperationIds = new Set<string>();
  private readonly operationRetryTimers = new Map<string, ReturnType<typeof setTimeout>>();
  private readonly processingInboundOperationIds = new Set<string>();
  private readonly processingHistoryBlockIds = new Set<string>();

  getDeviceId(): string | null {
    return this.deviceId;
  }

  getIdentityId(): string | null {
    return this.identityId;
  }

  setIdentityRef(identityRef: string | null): void {
    if (identityRef !== null && !isProfileIdentityRef(identityRef)) {
      throw new Error("La referencia de identidad del perfil no es válida.");
    }
    this.identityRef = identityRef;
  }

  async requestProfileAvatarSync(
    ownerIdentityRef: string,
    knownVersion = 0,
    knownManifestHash = "",
  ): Promise<string> {
    if (!isProfileIdentityRef(ownerIdentityRef)) {
      throw new Error("La referencia del perfil que se va a sincronizar no es válida.");
    }
    if (!Number.isSafeInteger(knownVersion) || knownVersion < 0
      || (knownManifestHash && !/^[a-f0-9]{64}$/.test(knownManifestHash))) {
      throw new Error("La versión local del perfil no es válida.");
    }
    const pending = [...this.profileSyncRequests.entries()].find(
      ([, request]) => request.ownerIdentityRef === ownerIdentityRef,
    );
    if (pending) return pending[0];

    await this.start();
    await this.waitForSocketOpen();
    if (!this.identityRef) {
      throw new Error("No se pudo identificar la cuenta Web para sincronizar la foto.");
    }
    const socket = this.socket;
    if (!socket || socket.readyState !== WebSocket.OPEN) {
      throw new Error("Realtime se desconectó antes de solicitar la foto.");
    }
    const requestId = crypto.randomUUID();
    this.profileSyncRequests.set(requestId, { ownerIdentityRef });
    socket.send(JSON.stringify({
      type: "profile_avatar_sync_request",
      request_id: requestId,
      owner_identity_ref: ownerIdentityRef,
      known_version: knownVersion,
      known_manifest_hash: knownManifestHash,
    }));
    return requestId;
  }

  requestContactNamesSync(): boolean {
    if (
      !this.identityId
      || !this.deviceId
      || this.socket?.readyState !== WebSocket.OPEN
    ) return false;
    this.socket.send(JSON.stringify({
      type: "contact_names_sync_request",
      request_id: crypto.randomUUID(),
    }));
    return true;
  }

  async rebindRevokedDevice(): Promise<void> {
    this.close();
    await removeKeyPair();
    this.deviceId = null;
    this.identityId = null;
    await this.start();
  }

  async requestHistoryTransfer(
    recipientDeviceId: string,
    transferId = crypto.randomUUID(),
  ): Promise<string> {
    await this.start();
    await this.waitForSocketOpen();
    if (!this.identityId || !this.deviceId) {
      throw new Error("No se pudo identificar este navegador en Realtime.");
    }
    const keyPair = await getEd25519KeyPair();
    const signature = await signDeviceOperation(
      keyPair,
      requestSigningBytes(
        transferId,
        this.identityId,
        this.deviceId,
        this.identityId,
        recipientDeviceId,
      ),
    );
    await this.waitForSocketOpen();
    const socket = this.socket;
    if (!socket || socket.readyState !== WebSocket.OPEN) {
      throw new Error("La conexión Realtime se interrumpió antes de enviar la solicitud.");
    }
    socket.send(JSON.stringify({
      type: "history_transfer_request",
      transfer_id: transferId,
      recipient_identity_id: this.identityId,
      recipient_device_id: recipientDeviceId,
      signature,
    }));
    return transferId;
  }

  async cancelHistoryTransfer(transferId: string): Promise<void> {
    if (!this.identityId || !this.deviceId) {
      throw new Error("No se pudo identificar el dispositivo Web.");
    }
    const scopeKey = `${this.identityId}:${this.deviceId}`;
    const transfer = await historyTransfer(scopeKey, transferId);
    if (!transfer || transfer.status !== "RECEIVING"
      || !transfer.senderIdentityId || !transfer.senderDeviceId) {
      throw new Error("No existe una transferencia activa que cancelar.");
    }
    const reason = "user_cancelled";
    const keyPair = await getEd25519KeyPair();
    const signature = await signDeviceOperation(keyPair, cancelSigningBytes({
      transferId,
      reason,
      senderIdentityId: transfer.senderIdentityId,
      senderDeviceId: transfer.senderDeviceId,
      recipientIdentityId: this.identityId,
      recipientDeviceId: this.deviceId,
    }));
    this.sendTransferFrame({
      type: "history_transfer_cancel",
      transfer_id: transferId,
      reason,
      signature,
    });
    await discardHistoryTransfer(scopeKey, transferId);
    this.dispatchHistoryTransferEvent("jchat:history-transfer-cancelled", { transferId });
  }

  sendText(
    recipientIdentityId: string,
    recipientDeviceId: string,
    conversationId: string,
    text: string,
  ): boolean {
    if (!text.trim() || this.socket?.readyState !== WebSocket.OPEN) return false;
    const messageId = crypto.randomUUID();
    const operationId = messageId;
    const payload = base64Url(new TextEncoder().encode(text));
    this.socket.send(JSON.stringify({
      type: "send",
      message_id: messageId,
      operation_id: operationId,
      kind: "MESSAGE_CREATED",
      conversation_id: conversationId,
      recipient_identity_id: recipientIdentityId,
      recipient_device_id: recipientDeviceId,
      encrypted_payload: payload,
      client_created_at: Date.now(),
      sender_sequence: Date.now(),
    }));
    return true;
  }

  async queueText(
    recipientIdentityId: string,
    recipientDeviceId: string,
    conversationId: string,
    text: string,
  ): Promise<PendingWebOperation | null> {
    const trimmed = text.trim();
    if (!trimmed) return null;
    const operationId = crypto.randomUUID();
    const createdAt = Date.now();
    const operation: PendingWebOperation = {
      operationId,
      messageId: operationId,
      conversationId,
      recipientIdentityId,
      recipientDeviceId,
      encryptedPayload: base64Url(new TextEncoder().encode(trimmed)),
      clientCreatedAt: createdAt,
      senderSequence: createdAt,
    };
    const scopeKey = `${this.identityId ?? "unknown"}:${this.deviceId ?? "unknown"}`;
    const existingConversation = (await persistedConversations(scopeKey))
      .find((conversation) => conversation.conversationId === conversationId);
    await putPersistedConversation({
      ...existingConversation,
      scopeKey,
      conversationId,
      canonicalConversationId: existingConversation?.canonicalConversationId ?? conversationId,
      kind: existingConversation?.kind ?? "DIRECT",
      title: existingConversation?.title || "Conversación",
      localIdentityId: this.identityId ?? existingConversation?.localIdentityId ?? "",
      peerIdentityId: existingConversation?.peerIdentityId ?? recipientIdentityId,
      peerDeviceId: existingConversation?.peerDeviceId ?? recipientDeviceId,
      lastActivityAt: Math.max(existingConversation?.lastActivityAt ?? 0, createdAt),
    });
    await savePersistedMessage({
      scopeKey,
      messageId: operationId,
      operationId,
      conversationId,
      senderIdentityId: this.identityId ?? "",
      senderDeviceId: this.deviceId ?? undefined,
      recipientIdentityId,
      recipientDeviceId,
      messageType: "TEXT",
      encryptedPayload: operation.encryptedPayload,
      text: trimmed,
      clientCreatedAt: createdAt,
      senderSequence: createdAt,
      deliveryState: "PENDING",
      isMine: true,
    });
    await putPendingWebOperation(operation);
    this.sendPendingOperation(operation);
    return operation;
  }

  acknowledge(
    messageId: string,
    senderIdentityId: string,
    senderDeviceId: string,
    operationId: string = messageId,
  ): boolean {
    if (this.socket?.readyState !== WebSocket.OPEN) return false;
    this.socket.send(JSON.stringify({
      type: "acknowledgment",
      message_id: messageId,
      operation_id: operationId,
      sender_identity_id: senderIdentityId,
      sender_device_id: senderDeviceId,
    }));
    return true;
  }

  markRead(
    messageId: string,
    senderIdentityId: string,
    senderDeviceId: string,
    operationId: string = messageId,
  ): boolean {
    if (this.socket?.readyState !== WebSocket.OPEN) return false;
    this.socket.send(JSON.stringify({
      type: "read",
      message_id: messageId,
      operation_id: operationId,
      sender_identity_id: senderIdentityId,
      sender_device_id: senderDeviceId,
    }));
    return true;
  }

  start(): Promise<void> {
    if (this.socket?.readyState === WebSocket.OPEN) {
      return Promise.resolve();
    }
    if (this.socket?.readyState === WebSocket.CONNECTING) {
      return this.waitForSocketOpen();
    }
    this.stopped = false;
    if (this.startPromise) return this.startPromise;

    const starting = this.registerDevice()
      .then(() => this.connect())
      .finally(() => {
        this.startPromise = null;
      });
    this.startPromise = starting;
    return starting;
  }

  private waitForSocketOpen(timeoutMs = 15_000): Promise<void> {
    const socket = this.socket;
    if (socket?.readyState === WebSocket.OPEN) return Promise.resolve();
    if (!socket || socket.readyState === WebSocket.CLOSED
      || socket.readyState === WebSocket.CLOSING) {
      return Promise.reject(new Error("La conexión Realtime no está disponible."));
    }
    const deadline = Date.now() + timeoutMs;
    return new Promise((resolve, reject) => {
      const checkSocket = () => {
        if (this.socket !== socket) {
          reject(new Error("La conexión Realtime se interrumpió."));
          return;
        }
        if (socket.readyState === WebSocket.OPEN) {
          resolve();
          return;
        }
        if (socket.readyState === WebSocket.CLOSED
          || socket.readyState === WebSocket.CLOSING) {
          reject(new Error("La conexión Realtime se cerró antes de completar la solicitud."));
          return;
        }
        if (Date.now() >= deadline) {
          reject(new Error("Realtime tardó demasiado en conectarse. Inténtalo de nuevo."));
          return;
        }
        setTimeout(checkSocket, 50);
      };
      checkSocket();
    });
  }

  close(): void {
    this.stopped = true;
    this.socketGeneration += 1;
    this.profileSyncRequests.clear();
    if (this.tokenTimer) clearTimeout(this.tokenTimer);
    this.tokenTimer = null;
    if (this.reconnectTimer) clearTimeout(this.reconnectTimer);
    this.reconnectTimer = null;
    this.renewalController?.abort();
    this.renewalController = null;
    this.renewalPromise = null;
    this.renewalInProgress = false;
    this.detachAndCloseSocket();
    this.socket = null;
  }

  private detachAndCloseSocket(): void {
    const socket = this.socket;
    this.inFlightOperationIds.clear();
    this.operationRetryTimers.forEach((timer) => clearTimeout(timer));
    this.operationRetryTimers.clear();
    if (!socket) return;
    socket.onopen = null;
    socket.onmessage = null;
    socket.onclose = null;
    socket.onerror = null;
    if (socket.readyState === WebSocket.OPEN
      || socket.readyState === WebSocket.CONNECTING) {
      socket.close();
    }
  }

  private async registerDevice(): Promise<void> {
    const keyPair = await getEd25519KeyPair();
    const signingPublicKey = await publicKeyRaw(keyPair);
    const requestResponse = await fetch(
      WEB_DEVICE_REGISTER_REQUEST,
      {
        method: "POST",
        credentials: "same-origin",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          signingPublicKey,
          deviceName: "Navegador web",
        }),
        cache: "no-store",
      },
    );
    let challenge: WebDeviceChallenge & { message?: string };
    try {
      challenge = await readApiJson<WebDeviceChallenge & { message?: string }>(
        requestResponse,
        "Registro del dispositivo Web",
      );
    } catch (error) {
      if (requestResponse.status === 403 && error instanceof Error) {
        throw new Error(
          "Registro Web rechazado (HTTP 403). La sesión debe ser de tipo WEB y no puede estar vinculada a otro dispositivo o a uno revocado. " +
            error.message,
        );
      }
      throw error;
    }
    if (!requestResponse.ok) {
      if (requestResponse.status === 403) {
        throw new Error(
          `Registro Web rechazado (HTTP 403): ${challenge.message ?? "el backend no autorizó esta sesión o dispositivo."} ` +
            "La sesión debe ser de tipo WEB y pertenecer al dispositivo vinculado.",
        );
      }
      throw new Error(
        challenge.message ?? `No se pudo registrar el dispositivo Web (HTTP ${requestResponse.status}).`,
      );
    }
    if (challenge.registered === true && typeof challenge.deviceId === "string") {
      this.deviceId = challenge.deviceId;
      return;
    }
    if (
      typeof challenge.deviceId !== "string"
      || typeof challenge.challengeId !== "string"
      || typeof challenge.nonce !== "string"
      || typeof challenge.expiresAt !== "number"
      || typeof challenge.userId !== "number"
      || typeof challenge.identityId !== "string"
      || typeof challenge.sessionId !== "string"
      || typeof challenge.serverId !== "string"
    ) {
      throw new Error("El servidor no devolvió un desafío Web válido.");
    }

    const canonical = [
      "JCHAT_WEB_DEVICE_REGISTER_V1",
      `user_id=${challenge.userId}`,
      `identity_id=${challenge.identityId}`,
      `session_id=${challenge.sessionId}`,
      `challenge_id=${challenge.challengeId}`,
      `device_id=${challenge.deviceId}`,
      `server_id=${challenge.serverId}`,
      `expires_at=${challenge.expiresAt}`,
      `nonce=${challenge.nonce}`,
      `device_public_key=${signingPublicKey}`,
    ].join("\n") + "\n";
    const confirmResponse = await fetch(
      WEB_DEVICE_REGISTER_CONFIRM,
      {
        method: "POST",
        credentials: "same-origin",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          challengeId: challenge.challengeId,
          signature: base64Url(await crypto.subtle.sign(
            { name: "Ed25519" },
            keyPair.privateKey,
            new TextEncoder().encode(canonical),
          )),
        }),
        cache: "no-store",
      },
    );
    const confirmed = await readApiJson<{
      success?: boolean;
      deviceId?: string;
      message?: string;
    }>(confirmResponse, "Confirmación del dispositivo Web");
    if (!confirmResponse.ok || confirmed.success !== true || typeof confirmed.deviceId !== "string") {
      throw new Error(
        confirmed.message ??
          `No se pudo confirmar el dispositivo Web (HTTP ${confirmResponse.status}).`,
      );
    }
    this.deviceId = confirmed.deviceId;
  }

  private async connect(): Promise<void> {
    if (!this.deviceId || this.stopped) return;
    if (this.socket?.readyState === WebSocket.OPEN
      || this.socket?.readyState === WebSocket.CONNECTING) {
      return;
    }

    const token = await this.getRealtimeToken();
    if (this.stopped) return;
    if (typeof token.identityId === "string") {
      this.identityId = token.identityId;
    }
    if (typeof token.deviceId === "string") {
      this.deviceId = token.deviceId;
    }

    const protocol = window.location.protocol === "https:" ? "wss:" : "ws:";
    const generation = ++this.socketGeneration;
    const socket = new WebSocket(
      `${protocol}//${window.location.host}/ws`,
      ["jchat.v1", `jchat.auth.${token.accessToken}`],
    );
    this.socket = socket;

    socket.onopen = () => {
      if (this.stopped || this.socket !== socket || generation !== this.socketGeneration) {
        socket.close();
        return;
      }
      this.reconnectAttempt = 0;
      this.scheduleTokenRenewal(token.expiresAt);
      if (!this.requestContactNamesSync()) {
        console.error("[JChat realtime] No se pudo solicitar la sincronización de contactos.");
      }
      void this.retryPendingOperations().catch((error: unknown) => {
        console.error("[JChat realtime] No se pudieron reintentar operaciones pendientes.", error);
      });
      void this.replayPendingInboundOperations().catch((error: unknown) => {
        console.error("[JChat realtime] No se pudieron recuperar operaciones entrantes.", error);
      });
      void this.resumeHistoryTransfers().catch((error: unknown) => {
        console.error("[JChat realtime] No se pudieron reanudar transferencias de historial.", error);
      });
    };
    socket.onmessage = (event) => {
      if (this.socket !== socket || generation !== this.socketGeneration) return;
      void (async () => {
        try {
          const parsed = JSON.parse(event.data) as {
            type?: string;
            operation_id?: string;
            status?: string;
            [key: string]: unknown;
          };
          if (parsed.type === "profile_name_updated") {
            this.receiveProfileNameUpdate(parsed);
            return;
          }
          if (parsed.type === "contact_names_sync_request") return;
          if (parsed.type === "contact_names_sync_state") {
            await this.receiveContactNamesSyncState(parsed);
            return;
          }
          if (parsed.type === "profile_avatar_updated") {
            await this.receiveProfileAvatarUpdate(parsed as ProfileRealtimeFrame);
            return;
          }
          if (parsed.type === "profile_avatar_state") {
            await this.receiveProfileAvatarState(parsed as ProfileRealtimeFrame);
            return;
          }
          if (parsed.type === "profile_avatar_sync_status") {
            this.receiveProfileAvatarSyncStatus(parsed);
            return;
          }
          if (parsed.type === "history_transfer_offer") {
            try {
              await this.receiveHistoryTransferOffer(parsed);
            } catch (error: unknown) {
              this.dispatchHistoryTransferEvent("jchat:history-transfer-error", {
                message: error instanceof Error ? error.message : "Oferta de historial inválida.",
              });
              throw error;
            }
            return;
          }
          if (parsed.type === "history_transfer_block") {
            try {
              await this.receiveHistoryTransferBlock(parsed);
            } catch (error: unknown) {
              this.dispatchHistoryTransferEvent("jchat:history-transfer-error", {
                message: error instanceof Error ? error.message : "Bloque de historial inválido.",
                transferId: parsed.transfer_id,
                blockIndex: parsed.block_index,
              });
              throw error;
            }
            return;
          }
          if (parsed.type === "history_transfer_ack") {
            this.dispatchHistoryTransferEvent("jchat:history-transfer-ack", parsed);
            return;
          }
          if (parsed.type === "history_transfer_complete") {
            this.dispatchHistoryTransferEvent("jchat:history-transfer-remote-complete", parsed);
            return;
          }
          if (parsed.type === "history_transfer_cancel") {
            await this.receiveHistoryTransferCancel(parsed);
            return;
          }
          if (parsed.type === "error" && typeof parsed.code === "string"
            && parsed.code.startsWith("history_transfer_")) {
            this.dispatchHistoryTransferEvent("jchat:history-transfer-error", {
              message: typeof parsed.message === "string"
                ? parsed.message
                : "Error de transferencia de historial.",
            });
            if (parsed.code === "history_transfer_recipient_offline") {
              setTimeout(() => {
                void this.resumeHistoryTransfers().catch((error: unknown) => {
                  console.error("[JChat realtime] No se pudo reintentar la solicitud de historial.", error);
                });
              }, 5000);
            }
            return;
          }
          if (parsed.type === "device_revoked") {
            console.info("[JChat realtime] device_revoked recibido", {
              deviceId: this.deviceId,
            });
            this.stopped = true;
            this.socketGeneration += 1;
            this.clearTimers();
            socket.close();
            if (
              typeof window !== "undefined"
              && typeof window.dispatchEvent === "function"
              && typeof CustomEvent !== "undefined"
            ) {
              window.dispatchEvent(new CustomEvent("jchat:device-revoked"));
            }
            return;
          }
          if (parsed.type === "acknowledgment" && typeof parsed.operation_id === "string") {
            if (
              parsed.status === "delivered"
              || parsed.status?.startsWith("rejected_")
            ) {
              this.inFlightOperationIds.delete(parsed.operation_id);
              this.clearOperationRetry(parsed.operation_id);
              await removePendingWebOperation(parsed.operation_id);
            } else if (parsed.status === "recipient_offline") {
              this.inFlightOperationIds.delete(parsed.operation_id);
              this.scheduleOperationRetry(parsed.operation_id);
            }
            return;
          }
          if (parsed.type === "read") {
            const read = parsed as {
              message_id?: string;
              operation_id?: string;
              sender_identity_id?: string;
              sender_device_id?: string;
              recipient_identity_id?: string;
              recipient_device_id?: string;
            };
            if (
              typeof read.message_id === "string"
              && typeof read.sender_identity_id === "string"
              && typeof read.sender_device_id === "string"
            ) {
              if (typeof window !== "undefined" && typeof CustomEvent !== "undefined") {
                window.dispatchEvent(new CustomEvent("jchat:realtime-read", {
                  detail: {
                    ...read,
                    operation_id: read.operation_id || read.message_id,
                  },
                }));
              }
            }
            return;
          }
          if (parsed.type === "delivery") {
            const delivery = parsed as {
              message_id?: string;
              operation_id?: string;
              conversation_id?: string;
              sender_identity_id?: string;
              sender_device_id?: string;
              encrypted_payload?: string;
              client_created_at?: number;
            };
            if (
              typeof delivery.message_id === "string"
              && typeof delivery.sender_identity_id === "string"
              && typeof delivery.sender_device_id === "string"
              && typeof delivery.encrypted_payload === "string"
            ) {
              const operationId = delivery.operation_id || delivery.message_id;
              const receipt = {
                operationId,
                messageId: delivery.message_id,
                conversationId: delivery.conversation_id,
                senderIdentityId: delivery.sender_identity_id,
                senderDeviceId: delivery.sender_device_id,
                encryptedPayload: delivery.encrypted_payload,
                clientCreatedAt: delivery.client_created_at,
              };
              await this.processInboundOperation(receipt);
              this.acknowledge(
                delivery.message_id,
                delivery.sender_identity_id,
                delivery.sender_device_id,
                operationId,
              );
            }
          }
        } catch (error: unknown) {
          console.error("[JChat realtime] No se pudo procesar el frame Realtime.", error);
        }
      })();
    };
    socket.onclose = () => {
      if (this.socket !== socket || generation !== this.socketGeneration) return;
      this.socket = null;
      this.inFlightOperationIds.clear();
      this.profileSyncRequests.clear();
      socket.onopen = null;
      socket.onmessage = null;
      socket.onerror = null;
      if (this.stopped) return;
      if (this.renewalInProgress) return;
      this.scheduleReconnect();
    };
    socket.onerror = () => socket.close();
  }

  private async authorizedDeviceKey(deviceId: string): Promise<string> {
    const response = await fetch("/api/identities/devices", {
      credentials: "same-origin",
      headers: { Accept: "application/json" },
      cache: "no-store",
    });
    const body = await readApiJson<Array<{
      deviceId?: string;
      signingPublicKey?: string;
      status?: string;
    }>>(response, "No se pudo verificar el dispositivo emisor");
    if (!response.ok) {
      throw new Error(`No se pudo verificar el dispositivo emisor (HTTP ${response.status}).`);
    }
    const device = body.find(
      (candidate) => candidate.deviceId === deviceId && candidate.status === "ACTIVE",
    );
    if (!device?.signingPublicKey) {
      throw new Error("El dispositivo emisor no está autorizado o fue revocado.");
    }
    return device.signingPublicKey;
  }

  private receiveProfileNameUpdate(event: Record<string, unknown>): void {
    if (
      typeof event.owner_identity_id !== "string"
      || typeof event.owner_identity_ref !== "string"
      || !isProfileIdentityRef(event.owner_identity_ref)
      || typeof event.owner_user_id !== "string"
      || typeof event.username !== "string"
      || !PUBLIC_USERNAME_PATTERN.test(event.username)
      || !Number.isSafeInteger(event.updated_at)
      || (event.updated_at as number) < 1
    ) {
      throw new Error("La actualización recibida del nombre público no es válida.");
    }
    if (typeof window !== "undefined" && typeof CustomEvent !== "undefined") {
      window.dispatchEvent(new CustomEvent("jchat:profile-name-updated", {
        detail: event,
      }));
    }
  }

  private async receiveContactNamesSyncState(
    event: Record<string, unknown>,
  ): Promise<void> {
    const identityId = this.identityId;
    const deviceId = this.deviceId;
    if (
      !identityId
      || !deviceId
      || event.owner_identity_id !== identityId
      || typeof event.request_id !== "string"
      || !UUID_PATTERN.test(event.request_id)
      || !Array.isArray(event.contacts)
      || event.contacts.length > 1_000
    ) {
      throw new Error("La sincronización recibida de nombres guardados no es válida.");
    }

    const seenIdentityIds = new Set<string>();
    const contacts: Array<Omit<PersistedWebContactName, "scopeKey">> =
      event.contacts.map((entry: unknown) => {
        if (!entry || typeof entry !== "object") {
          throw new Error("Un nombre de contacto sincronizado no es válido.");
        }
        const contact = entry as Record<string, unknown>;
        if (
          typeof contact.contact_identity_id !== "string"
          || !UUID_PATTERN.test(contact.contact_identity_id)
          || (
            contact.contact_identity_ref !== undefined
            && contact.contact_identity_ref !== null
            && (
              typeof contact.contact_identity_ref !== "string"
              || !isProfileIdentityRef(contact.contact_identity_ref)
            )
          )
          || (
            contact.local_name !== null
            && (
              typeof contact.local_name !== "string"
              || contact.local_name.trim().length === 0
              || contact.local_name.trim().length > 120
              || /[\u0000-\u001f\u007f-\u009f]/u.test(contact.local_name)
            )
          )
        ) {
          throw new Error("Un contacto sincronizado no es válido.");
        }
        const contactIdentityId = contact.contact_identity_id.toLowerCase();
        if (contactIdentityId === identityId.toLowerCase()
          || seenIdentityIds.has(contactIdentityId)) {
          throw new Error("La sincronización contiene un contacto duplicado o propio.");
        }
        seenIdentityIds.add(contactIdentityId);
        return {
          contactIdentityId,
          contactIdentityRef: typeof contact.contact_identity_ref === "string"
            ? contact.contact_identity_ref
            : null,
          localName: typeof contact.local_name === "string"
            ? contact.local_name.trim()
            : null,
        };
      });

    const scopeKey = `${identityId}:${deviceId}`;
    await replacePersistedContactNames(scopeKey, contacts);
    if (typeof window !== "undefined" && typeof CustomEvent !== "undefined") {
      window.dispatchEvent(new CustomEvent("jchat:contact-names-updated", {
        detail: { ownerIdentityId: identityId, contacts },
      }));
    }
    for (const contact of contacts) {
      if (!contact.contactIdentityRef) continue;
      const current = await persistedProfile(scopeKey, contact.contactIdentityId);
      await this.requestProfileAvatarSync(
        contact.contactIdentityRef,
        current?.avatarVersion ?? 0,
        current?.avatarManifestHash ?? "",
      );
    }
  }

  private async receiveProfileAvatarUpdate(event: ProfileRealtimeFrame): Promise<void> {
    const verified = await this.verifyProfileRealtimeFrame(event);
    const manifestHash = await profileAvatarManifestHash(verified.manifest);
    const scopeKey = this.profileScopeKey();
    const current = await persistedProfile(scopeKey, verified.ownerIdentityId);
    this.assertProfileVersion(current, verified.manifest.avatar_version, manifestHash);

    if (verified.manifest.status === "REMOVED") {
      await this.saveProfileAvatar(
        verified,
        manifestHash,
        null,
      );
      return;
    }

    if (
      current?.avatarVersion === verified.manifest.avatar_version
      && current.avatarManifestHash === manifestHash
      && current.avatarDataUrl
    ) {
      return;
    }

    await this.requestProfileAvatarSync(verified.manifest.identity_ref);
  }

  private async receiveProfileAvatarState(event: ProfileRealtimeFrame): Promise<void> {
    const requestId = event.request_id;
    if (typeof requestId !== "string") {
      throw new Error("La respuesta de sincronización de foto no incluye su solicitud.");
    }
    const request = this.profileSyncRequests.get(requestId);
    if (!request) return;
    try {
      const verified = await this.verifyProfileRealtimeFrame(event);
      if (verified.manifest.identity_ref !== request.ownerIdentityRef) {
        throw new Error("La foto recibida no corresponde al perfil solicitado.");
      }

      let avatarDataUrl: string | null = null;
      if (verified.manifest.status === "AVAILABLE") {
        if (typeof event.image_bytes !== "string") {
          throw new Error("Realtime devolvió el manifiesto sin los bytes de la foto.");
        }
        const image = decodeBase64Url(event.image_bytes);
        if (!await validateProfileAvatarImage(verified.manifest, image)) {
          throw new Error("La foto recibida no coincide con su manifiesto firmado.");
        }
        avatarDataUrl = bytesToDataUrl(image);
      }
      const manifestHash = await profileAvatarManifestHash(verified.manifest);
      const current = await persistedProfile(
        this.profileScopeKey(),
        verified.ownerIdentityId,
      );
      this.assertProfileVersion(current, verified.manifest.avatar_version, manifestHash);
      await this.saveProfileAvatar(verified, manifestHash, avatarDataUrl);
    } finally {
      this.profileSyncRequests.delete(requestId);
    }
  }

  private receiveProfileAvatarSyncStatus(event: Record<string, unknown>): void {
    if (typeof event.request_id !== "string") return;
    const request = this.profileSyncRequests.get(event.request_id);
    if (!request) return;
    this.profileSyncRequests.delete(event.request_id);
    if (typeof window !== "undefined" && typeof CustomEvent !== "undefined") {
      window.dispatchEvent(new CustomEvent("jchat:profile-avatar-sync-status", {
        detail: {
          ownerIdentityRef: request.ownerIdentityRef,
          status: typeof event.status === "string" ? event.status : "unknown",
        },
      }));
    }
  }

  private async verifyProfileRealtimeFrame(event: ProfileRealtimeFrame): Promise<{
    ownerIdentityId: string;
    ownerUserId: string;
    manifest: ProfileAvatarManifest;
    policy: ProfileAvatarPolicy;
  }> {
    const manifest = event.manifest;
    const policy = event.policy;
    const ownerIdentityId = event.owner_identity_id;
    const ownerUserId = event.owner_user_id;
    if (
      typeof ownerIdentityId !== "string"
      || typeof ownerUserId !== "string"
      || !/^\d+$/.test(ownerUserId)
      || !manifest
      || !policy
      || typeof event.signature !== "string"
      || typeof event.policy_signature !== "string"
      || !isValidProfileAvatarManifest(manifest)
      || !isValidProfileAvatarPolicy(policy)
      || manifest.identity_ref !== policy.owner_identity_ref
    ) {
      throw new Error("El estado de foto de perfil recibido tiene datos inválidos.");
    }

    const routeResponse = await fetch(
      `/api/identities/realtime-route/${encodeURIComponent(ownerUserId)}`,
      {
        credentials: "same-origin",
        headers: { Accept: "application/json" },
        cache: "no-store",
      },
    );
    const route = await readApiJson<RealtimeProfileRoute>(
      routeResponse,
      "No se pudo verificar la identidad del perfil",
    );
    if (
      !routeResponse.ok
      || route.identityId !== ownerIdentityId
      || route.identityRef !== manifest.identity_ref
      || !Array.isArray(route.activeDevices)
    ) {
      throw new Error("El servidor no confirmó la identidad propietaria de la foto.");
    }

    const manifestKey = await this.profileDevicePublicKey(
      route,
      manifest.signing_device_id,
      manifest.signing_key_id,
    );
    const policyKey = await this.profileDevicePublicKey(
      route,
      policy.signing_device_id,
      policy.signing_key_id,
    );
    if (!await verifyDeviceOperation(
      manifestKey,
      profileAvatarManifestSigningBytes(manifest),
      event.signature,
    ) || !await verifyDeviceOperation(
      policyKey,
      profileAvatarPolicySigningBytes(policy),
      event.policy_signature,
    )) {
      throw new Error("La firma de la foto o de sus permisos no es válida.");
    }

    const isOwner = this.identityRef === manifest.identity_ref
      && this.identityId === ownerIdentityId;
    if (!isOwner && (!this.identityRef
      || !policy.recipient_identity_refs.includes(this.identityRef))) {
      throw new Error("La política del perfil no autoriza a este navegador.");
    }
    return { ownerIdentityId, ownerUserId, manifest, policy };
  }

  private async profileDevicePublicKey(
    route: RealtimeProfileRoute,
    deviceId: string,
    expectedKeyId: string,
  ): Promise<string> {
    const device = route.activeDevices?.find((candidate) => candidate.deviceId === deviceId);
    if (!device?.signingPublicKey) {
      throw new Error("No se encontró el dispositivo que firmó el perfil.");
    }
    const publicKeyBytes = decodeBase64Url(device.signingPublicKey);
    if (publicKeyBytes.byteLength !== 32) {
      throw new Error("La clave de firma del dispositivo del perfil no es válida.");
    }
    const domain = new TextEncoder().encode("JCHAT:DEVICE-KEY-ID:V1\0");
    const keyMaterial = new Uint8Array(domain.length + publicKeyBytes.length);
    keyMaterial.set(domain);
    keyMaterial.set(publicKeyBytes, domain.length);
    const keyId = `dk1:${encodeBase64Url(
      new Uint8Array(await crypto.subtle.digest("SHA-256", keyMaterial)),
    )}`;
    if (keyId !== expectedKeyId) {
      throw new Error("La clave de firma no coincide con el identificador del manifiesto.");
    }
    return device.signingPublicKey;
  }

  private assertProfileVersion(
    current: PersistedWebProfile | null,
    version: number,
    manifestHash: string,
  ): void {
    if (!current?.avatarVersion || !current.avatarManifestHash) return;
    if (version < current.avatarVersion
      || (version === current.avatarVersion && manifestHash !== current.avatarManifestHash)) {
      throw new Error("Se rechazó una actualización de foto antigua o en conflicto.");
    }
  }

  private async saveProfileAvatar(
    verified: {
      ownerIdentityId: string;
      ownerUserId: string;
      manifest: ProfileAvatarManifest;
      policy: ProfileAvatarPolicy;
    },
    manifestHash: string,
    avatarDataUrl: string | null,
  ): Promise<void> {
    const scopeKey = this.profileScopeKey();
    const current = await persistedProfile(scopeKey, verified.ownerIdentityId);
    await putPersistedProfile({
      ...current,
      scopeKey,
      identityId: verified.ownerIdentityId,
      identityRef: verified.manifest.identity_ref,
      userId: verified.ownerUserId,
      avatarVersion: verified.manifest.avatar_version,
      avatarManifestHash: manifestHash,
      avatarDataUrl,
    });
    if (typeof window !== "undefined" && typeof CustomEvent !== "undefined") {
      window.dispatchEvent(new CustomEvent("jchat:profile-avatar-updated", {
        detail: {
          ownerIdentityId: verified.ownerIdentityId,
          ownerUserId: verified.ownerUserId,
          ownerIdentityRef: verified.manifest.identity_ref,
          avatarVersion: verified.manifest.avatar_version,
          avatarManifestHash: manifestHash,
          avatarDataUrl,
        },
      }));
    }
  }

  private profileScopeKey(): string {
    if (!this.identityId || !this.deviceId) {
      throw new Error("Este navegador todavía no tiene una identidad Realtime activa.");
    }
    return `${this.identityId}:${this.deviceId}`;
  }

  private async resumeHistoryTransfers(): Promise<void> {
    if (!this.identityId || !this.deviceId || this.socket?.readyState !== WebSocket.OPEN) return;
    const scopeKey = `${this.identityId}:${this.deviceId}`;
    const transfers = await activeHistoryTransfers(scopeKey);
    for (const transfer of transfers) {
      if (transfer.senderDeviceId) {
        await this.requestHistoryTransfer(transfer.senderDeviceId, transfer.transferId);
      }
    }
  }

  private async receiveHistoryTransferOffer(event: Record<string, unknown>): Promise<void> {
    const transferId = event.transfer_id;
    const snapshotId = event.snapshot_id;
    const snapshotCutoffCursor = event.snapshot_cutoff_cursor;
    const totalBlocks = event.total_blocks;
    const snapshotHash = event.snapshot_hash;
    const senderIdentityId = event.sender_identity_id;
    const senderDeviceId = event.sender_device_id;
    const recipientIdentityId = event.recipient_identity_id;
    const recipientDeviceId = event.recipient_device_id;
    const signature = event.signature;
    if (
      typeof transferId !== "string"
      || typeof snapshotId !== "string"
      || typeof snapshotCutoffCursor !== "string"
      || !Number.isInteger(totalBlocks)
      || (totalBlocks as number) < 1
      || typeof snapshotHash !== "string"
      || typeof senderIdentityId !== "string"
      || typeof senderDeviceId !== "string"
      || typeof recipientIdentityId !== "string"
      || typeof recipientDeviceId !== "string"
      || typeof signature !== "string"
      || !this.identityId
      || !this.deviceId
      || recipientIdentityId !== this.identityId
      || recipientDeviceId !== this.deviceId
      || senderIdentityId !== this.identityId
      || senderDeviceId === this.deviceId
    ) {
      throw new Error("La oferta de transferencia de historial no es válida para este dispositivo.");
    }
    this.dispatchHistoryTransferEvent("jchat:history-transfer-progress", {
      transferId,
      stage: "offer_received",
      snapshotId,
      totalBlocks,
    });
    const publicKey = await this.authorizedDeviceKey(senderDeviceId);
    const verified = await verifyDeviceOperation(publicKey, startSigningBytes({
      transferId,
      snapshotId,
      snapshotCutoffCursor,
      totalBlocks: totalBlocks as number,
      snapshotHash,
      senderIdentityId,
      senderDeviceId,
      recipientIdentityId,
      recipientDeviceId,
    }), signature);
    if (!verified) throw new Error("La firma de inicio del snapshot no es válida.");

    const scopeKey = `${this.identityId}:${this.deviceId}`;
    const transfer: PersistedHistoryTransfer = {
      scopeKey,
      transferId,
      snapshotId,
      snapshotCutoffCursor,
      totalBlocks: totalBlocks as number,
      snapshotHash,
      status: "RECEIVING",
      senderIdentityId,
      senderDeviceId,
      recipientIdentityId,
      recipientDeviceId,
    };
    await beginHistoryTransfer(transfer);
    const blocks = await persistedHistoryBlocks(scopeKey, transferId);
    const receivedBlocks = blocks.map((block) => block.blockIndex).sort((a, b) => a - b);
    const keyPair = await getEd25519KeyPair();
    const resumeSignature = await signDeviceOperation(keyPair, resumeSigningBytes({
      transferId,
      snapshotId,
      receivedBlocks,
      recipientIdentityId,
      recipientDeviceId,
    }));
    this.sendTransferFrame({
      type: "history_transfer_resume",
      transfer_id: transferId,
      snapshot_id: snapshotId,
      received_blocks: receivedBlocks,
      signature: resumeSignature,
    });
    this.dispatchHistoryTransferEvent("jchat:history-transfer-started", {
      transferId,
      totalBlocks,
      snapshotCutoffCursor,
    });
  }

  private async receiveHistoryTransferBlock(event: Record<string, unknown>): Promise<void> {
    const transferId = event.transfer_id;
    const snapshotId = event.snapshot_id;
    const blockId = event.block_id;
    const operationId = event.operation_id;
    const blockIndex = event.block_index;
    const totalBlocks = event.total_blocks;
    const blockHash = event.block_hash;
    const payload = event.payload;
    const senderIdentityId = event.sender_identity_id;
    const senderDeviceId = event.sender_device_id;
    const signature = event.signature;
    this.dispatchHistoryTransferEvent("jchat:history-transfer-progress", {
      transferId,
      blockIndex,
      totalBlocks,
      stage: "block_received",
    });
    if (
      typeof transferId !== "string"
      || typeof snapshotId !== "string"
      || typeof blockId !== "string"
      || typeof operationId !== "string"
      || !Number.isInteger(blockIndex)
      || !Number.isInteger(totalBlocks)
      || typeof blockHash !== "string"
      || typeof payload !== "string"
      || typeof senderIdentityId !== "string"
      || typeof senderDeviceId !== "string"
      || typeof signature !== "string"
      || !this.identityId
      || !this.deviceId
    ) {
      throw new Error("El bloque de historial tiene campos inválidos.");
    }
    const scopeKey = `${this.identityId}:${this.deviceId}`;
    const transfer = await historyTransfer(scopeKey, transferId);
    if (
      !transfer
      || transfer.status !== "RECEIVING"
      || transfer.snapshotId !== snapshotId
      || transfer.totalBlocks !== totalBlocks
      || transfer.senderIdentityId !== senderIdentityId
      || transfer.senderDeviceId !== senderDeviceId
      || transfer.recipientIdentityId !== this.identityId
      || transfer.recipientDeviceId !== this.deviceId
      || blockId !== `${snapshotId}:${blockIndex}`
      || operationId !== blockId
      || (blockIndex as number) < 0
      || (blockIndex as number) >= transfer.totalBlocks
    ) {
      throw new Error("El bloque no pertenece a una transferencia activa.");
    }
    this.dispatchHistoryTransferEvent("jchat:history-transfer-progress", {
      transferId,
      blockIndex,
      totalBlocks,
      stage: "block_validated",
    });
    const processingId = `${scopeKey}:${transferId}:${blockIndex}`;
    if (this.processingHistoryBlockIds.has(processingId)) return;
    this.processingHistoryBlockIds.add(processingId);
    try {
      const publicKey = await this.authorizedDeviceKey(senderDeviceId);
      if (!await verifyDeviceOperation(publicKey, blockSigningBytes({
        transferId,
        snapshotId,
        blockId,
        blockIndex: blockIndex as number,
        totalBlocks: totalBlocks as number,
        blockHash,
      }), signature)) {
        throw new Error("La firma del bloque de historial no es válida.");
      }
      this.dispatchHistoryTransferEvent("jchat:history-transfer-progress", {
        transferId,
        blockIndex,
        totalBlocks,
        stage: "block_signature_verified",
      });
      const decodedPayload = decodeBase64Url(payload);
      if (decodedPayload.length === 0 || decodedPayload.length > 256 * 1024
        || await sha256Hex(decodedPayload) !== blockHash) {
        throw new Error("La integridad del bloque de historial no coincide.");
      }
      this.dispatchHistoryTransferEvent("jchat:history-transfer-progress", {
        transferId,
        blockIndex,
        totalBlocks,
        stage: "block_integrity_verified",
      });
      await persistHistoryBlock({
        scopeKey,
        transferId,
        blockIndex: blockIndex as number,
        blockId,
        operationId,
        blockHash,
        payload,
      });
      this.dispatchHistoryTransferEvent("jchat:history-transfer-progress", {
        transferId,
        stage: "block_persisted",
        blockIndex,
        totalBlocks,
      });

      const keyPair = await getEd25519KeyPair();
      const ackSignature = await signDeviceOperation(keyPair, ackSigningBytes({
        transferId,
        snapshotId,
        blockId,
        blockIndex: blockIndex as number,
        blockHash,
        recipientIdentityId: this.identityId,
        recipientDeviceId: this.deviceId,
      }));
      this.sendTransferFrame({
        type: "history_transfer_ack",
        transfer_id: transferId,
        snapshot_id: snapshotId,
        block_id: blockId,
        operation_id: operationId,
        block_index: blockIndex,
        block_hash: blockHash,
        signature: ackSignature,
      });
      this.dispatchHistoryTransferEvent("jchat:history-transfer-progress", {
        transferId,
        stage: "ack_sent",
        blockIndex,
        totalBlocks,
      });
      const blocks = await persistedHistoryBlocks(scopeKey, transferId);
      if (blocks.length === transfer.totalBlocks) {
        await this.finalizeReceivedSnapshot(transfer, blocks);
      }
    } finally {
      this.processingHistoryBlockIds.delete(processingId);
    }
  }

  private async receiveHistoryTransferCancel(event: Record<string, unknown>): Promise<void> {
    const transferId = event.transfer_id;
    const reason = event.reason;
    const senderIdentityId = event.sender_identity_id;
    const senderDeviceId = event.sender_device_id;
    const recipientIdentityId = event.recipient_identity_id;
    const recipientDeviceId = event.recipient_device_id;
    const signature = event.signature;
    if (
      typeof transferId !== "string"
      || typeof reason !== "string"
      || typeof senderIdentityId !== "string"
      || typeof senderDeviceId !== "string"
      || typeof recipientIdentityId !== "string"
      || typeof recipientDeviceId !== "string"
      || typeof signature !== "string"
      || !this.identityId
      || !this.deviceId
    ) {
      throw new Error("La cancelación de historial tiene campos inválidos.");
    }
    const scopeKey = `${this.identityId}:${this.deviceId}`;
    const transfer = await historyTransfer(scopeKey, transferId);
    if (
      !transfer
      || transfer.senderIdentityId !== senderIdentityId
      || transfer.senderDeviceId !== senderDeviceId
      || transfer.recipientIdentityId !== recipientIdentityId
      || transfer.recipientDeviceId !== recipientDeviceId
      || recipientIdentityId !== this.identityId
      || recipientDeviceId !== this.deviceId
    ) {
      throw new Error("La cancelación no corresponde a esta transferencia.");
    }
    const publicKey = await this.authorizedDeviceKey(senderDeviceId);
    if (!await verifyDeviceOperation(publicKey, cancelSigningBytes({
      transferId,
      reason,
      senderIdentityId,
      senderDeviceId,
      recipientIdentityId,
      recipientDeviceId,
    }), signature)) {
      throw new Error("La firma de cancelación de historial no es válida.");
    }
    await discardHistoryTransfer(scopeKey, transferId);
    this.dispatchHistoryTransferEvent("jchat:history-transfer-cancelled", { transferId });
  }

  private async finalizeReceivedSnapshot(
    transfer: PersistedHistoryTransfer,
    blocks: Awaited<ReturnType<typeof persistedHistoryBlocks>>,
  ): Promise<void> {
    const ordered = blocks.slice().sort((left, right) => left.blockIndex - right.blockIndex);
    if (ordered.some((block, index) => block.blockIndex !== index)) return;
    const decoded = ordered.map((block) => decodeBase64Url(block.payload));
    const byteLength = decoded.reduce((total, chunk) => total + chunk.length, 0);
    if (byteLength > 256 * 1024 * 1024) {
      throw new Error("El snapshot excede el límite de tamaño admitido por Web.");
    }
    const snapshotBytes = new Uint8Array(byteLength);
    let offset = 0;
    for (const chunk of decoded) {
      snapshotBytes.set(chunk, offset);
      offset += chunk.length;
    }
    if (await sha256Hex(snapshotBytes) !== transfer.snapshotHash) {
      throw new Error("El hash del snapshot completo no coincide.");
    }
    const snapshot = JSON.parse(new TextDecoder("utf-8", { fatal: true }).decode(snapshotBytes)) as {
      snapshotId?: string;
      localIdentityId?: string;
      snapshotCutoffCursor?: string;
      conversations?: Array<{
        conversationId?: string;
        kind?: string;
        title?: string;
        serverOrigin?: string;
        peerIdentityId?: string | null;
        peerDeviceId?: string | null;
        members?: string[];
      }>;
      messages?: Array<{
        messageId?: string;
        operationId?: string;
        conversationId?: string;
        senderIdentityRef?: string;
        senderDeviceId?: string | null;
        clientCreatedAt?: number;
        createdAt?: number;
        senderSequence?: number | null;
        acceptedAt?: number | null;
        deliveredAt?: number | null;
        serverSequence?: number | null;
        plaintext?: string;
        payloadBase64?: string;
        deliveryState?: string;
        readAt?: number | null;
        isMine?: boolean;
        encryptionMode?: string;
        deletedForEveryone?: boolean;
      }>;
    };
    if (
      snapshot.snapshotId !== transfer.snapshotId
      || snapshot.snapshotCutoffCursor !== transfer.snapshotCutoffCursor
      || snapshot.localIdentityId !== this.identityId
      || !Array.isArray(snapshot.conversations)
      || !Array.isArray(snapshot.messages)
      || !this.identityId
      || !this.deviceId
    ) {
      throw new Error("El contenido del snapshot no coincide con la oferta firmada.");
    }
    const scopeKey = `${this.identityId}:${this.deviceId}`;
    const selfConversationIds = new Set(
      snapshot.conversations
        .filter((conversation) => conversation.peerIdentityId === this.identityId)
        .map((conversation) => conversation.conversationId)
        .filter((conversationId): conversationId is string => Boolean(conversationId)),
    );
    const importedConversations = snapshot.conversations.filter(
      (conversation) => conversation.peerIdentityId !== this.identityId,
    );
    const conversationById = new Map<string, NonNullable<typeof snapshot.conversations>[number]>();
    const conversations: PersistedWebConversation[] = importedConversations.map((conversation) => {
      if (!conversation.conversationId || conversationById.has(conversation.conversationId)) {
        throw new Error("El snapshot contiene conversaciones duplicadas o sin ID.");
      }
      conversationById.set(conversation.conversationId, conversation);
      return {
        scopeKey,
        conversationId: conversation.conversationId,
        canonicalConversationId: conversation.conversationId,
        kind: conversation.kind === "GROUP" ? "GROUP" : "DIRECT",
        title: conversation.title || "Conversación",
        localIdentityId: this.identityId as string,
        peerIdentityId: conversation.peerIdentityId ?? undefined,
        peerDeviceId: conversation.peerDeviceId ?? undefined,
        serverOrigin: conversation.serverOrigin,
        members: conversation.members,
        lastActivityAt: 0,
      };
    });
    const messages: PersistedWebMessage[] = snapshot.messages
      .filter((message) => !selfConversationIds.has(message.conversationId ?? ""))
      .map((message) => {
        const conversation = message.conversationId
          ? conversationById.get(message.conversationId)
          : undefined;
        if (
          !conversation
          || !message.messageId
          || !message.operationId
          || !message.conversationId
          || !Number.isFinite(message.clientCreatedAt)
          || typeof message.isMine !== "boolean"
        ) {
          throw new Error("El snapshot contiene un mensaje incompleto o sin conversación.");
        }
        const peerIdentityId = conversation.peerIdentityId ?? "";
        const senderIdentityId = message.isMine
          ? this.identityId as string
          : message.senderIdentityRef || peerIdentityId;
        const recipientIdentityId = message.isMine
          ? peerIdentityId || undefined
          : this.identityId as string;
        const deliveryState = message.deliveryState === "DELIVERED"
          ? "DELIVERED"
          : message.deliveryState === "SENT"
            ? "SENT"
            : message.deliveryState === "FAILED"
              ? "FAILED"
              : "PENDING";
        const content = decodeWebMessagePayload(message.payloadBase64 ?? "");
        return {
          scopeKey,
          messageId: message.messageId,
          operationId: message.operationId,
          conversationId: message.conversationId,
          senderIdentityId,
          senderDeviceId: message.senderDeviceId ?? undefined,
          recipientIdentityId,
          recipientDeviceId: message.isMine
            ? conversation.peerDeviceId ?? undefined
            : this.deviceId ?? undefined,
          messageType: message.deletedForEveryone ? "TEXT" : content.messageType,
          encryptedPayload: message.payloadBase64 ?? "",
          text: message.deletedForEveryone
            ? WEB_DELETED_MESSAGE_PLACEHOLDER
            : content.messageType === "IMAGE"
              ? content.text
              : message.plaintext ?? content.text,
          clientCreatedAt: message.clientCreatedAt as number,
          createdAt: message.createdAt,
          senderSequence: message.senderSequence ?? undefined,
          acceptedAt: message.acceptedAt ?? undefined,
          deliveredAt: message.deliveredAt ?? undefined,
          serverSequence: message.serverSequence ?? undefined,
          encryptionMode: message.encryptionMode,
          deletedForEveryone: message.deletedForEveryone ?? false,
          deliveryState,
          readAt: message.readAt ?? undefined,
          isMine: message.isMine,
        };
      });
    for (const message of messages) {
      const conversation = conversations.find((candidate) => candidate.conversationId === message.conversationId);
      if (conversation) conversation.lastActivityAt = Math.max(conversation.lastActivityAt, message.clientCreatedAt);
    }
    await finalizeHistoryTransfer(transfer, conversations, messages);
    const keyPair = await getEd25519KeyPair();
    const signature = await signDeviceOperation(keyPair, completeSigningBytes({
      transferId: transfer.transferId,
      snapshotId: transfer.snapshotId,
      snapshotHash: transfer.snapshotHash,
      recipientIdentityId: this.identityId,
      recipientDeviceId: this.deviceId,
    }));
    this.sendTransferFrame({
      type: "history_transfer_complete",
      transfer_id: transfer.transferId,
      snapshot_id: transfer.snapshotId,
      snapshot_hash: transfer.snapshotHash,
      signature,
    });
    this.dispatchHistoryTransferEvent("jchat:history-transfer-complete", {
      transferId: transfer.transferId,
      snapshotId: transfer.snapshotId,
      messageCount: messages.length,
      conversationCount: conversations.length,
    });
  }

  private sendTransferFrame(frame: Record<string, unknown>): void {
    if (this.socket?.readyState !== WebSocket.OPEN) {
      throw new Error("La conexión WebSocket se cerró durante la transferencia de historial.");
    }
    this.socket.send(JSON.stringify(frame));
  }

  private dispatchHistoryTransferEvent(name: string, detail: Record<string, unknown>): void {
    if (typeof window !== "undefined" && typeof CustomEvent !== "undefined") {
      window.dispatchEvent(new CustomEvent(name, { detail }));
    }
  }

  private sendPendingOperation(operation: PendingWebOperation): void {
    if (
      this.socket?.readyState !== WebSocket.OPEN
      || this.inFlightOperationIds.has(operation.operationId)
    ) return;
    this.socket.send(JSON.stringify({
      type: "send",
      message_id: operation.messageId,
      operation_id: operation.operationId,
      kind: "MESSAGE_CREATED",
      conversation_id: operation.conversationId,
      recipient_identity_id: operation.recipientIdentityId,
      recipient_device_id: operation.recipientDeviceId,
      encrypted_payload: operation.encryptedPayload,
      client_created_at: operation.clientCreatedAt,
      sender_sequence: operation.senderSequence,
    }));
    this.inFlightOperationIds.add(operation.operationId);
  }

  private async retryPendingOperations(): Promise<void> {
    if (this.socket?.readyState !== WebSocket.OPEN) return;
    const pending = await pendingWebOperations();
    pending.forEach((operation) => this.sendPendingOperation(operation));
  }

  private scheduleOperationRetry(operationId: string): void {
    if (this.operationRetryTimers.has(operationId) || this.stopped) return;
    const timer = setTimeout(() => {
      this.operationRetryTimers.delete(operationId);
      this.inFlightOperationIds.delete(operationId);
      void this.retryPendingOperations().catch((error: unknown) => {
        console.error("[JChat realtime] No se pudo reintentar una operación offline.", error);
      });
    }, 5000);
    this.operationRetryTimers.set(operationId, timer);
  }

  private clearOperationRetry(operationId: string): void {
    const timer = this.operationRetryTimers.get(operationId);
    if (timer) clearTimeout(timer);
    this.operationRetryTimers.delete(operationId);
  }

  private dispatchInboundOperation(operation: {
    operationId: string;
    messageId: string;
    conversationId?: string;
    senderIdentityId: string;
    senderDeviceId: string;
    encryptedPayload: string;
    clientCreatedAt?: number;
  }): void {
    if (typeof window === "undefined" || typeof CustomEvent === "undefined") return;
    window.dispatchEvent(new CustomEvent("jchat:realtime-message", {
      detail: {
        operation_id: operation.operationId,
        message_id: operation.messageId,
        conversation_id: operation.conversationId,
        sender_identity_id: operation.senderIdentityId,
        sender_device_id: operation.senderDeviceId,
        encrypted_payload: operation.encryptedPayload,
        client_created_at: operation.clientCreatedAt,
      },
    }));
  }

  private async processInboundOperation(operation: {
    operationId: string;
    messageId: string;
    conversationId?: string;
    senderIdentityId: string;
    senderDeviceId: string;
    encryptedPayload: string;
    clientCreatedAt?: number;
  }): Promise<void> {
    if (this.processingInboundOperationIds.has(operation.operationId)) return;
    this.processingInboundOperationIds.add(operation.operationId);
    try {
      const result = await saveInboundOperation(operation);
      if (result === "applied") return;
      if (operation.conversationId) {
        const scopeKey = `${this.identityId ?? "unknown"}:${this.deviceId ?? "unknown"}`;
        const isMine = operation.senderIdentityId === this.identityId;
        const storedConversations = await persistedConversations(scopeKey);
        const existingConversation = storedConversations
          .find((conversation) => conversation.conversationId === operation.conversationId);
        const matchedConversation = existingConversation ?? (
          isMine
            ? undefined
            : storedConversations.find((conversation) =>
              conversation.kind === "DIRECT"
              && conversation.peerIdentityId === operation.senderIdentityId)
        );
        const targetConversationId =
          matchedConversation?.conversationId ?? operation.conversationId;
        const content = decodeWebMessagePayload(operation.encryptedPayload);
        await putPersistedConversation({
          ...matchedConversation,
          scopeKey,
          conversationId: targetConversationId,
          canonicalConversationId:
            matchedConversation?.canonicalConversationId ?? targetConversationId,
          kind: matchedConversation?.kind ?? "DIRECT",
          title: matchedConversation?.title || "Conversación",
          localIdentityId: this.identityId ?? "",
          peerIdentityId: matchedConversation?.peerIdentityId
            ?? (isMine ? undefined : operation.senderIdentityId),
          peerDeviceId: matchedConversation?.peerDeviceId
            ?? (isMine ? undefined : operation.senderDeviceId),
          members: matchedConversation?.members ?? [],
          serverOrigin: matchedConversation?.serverOrigin ?? "",
          lastActivityAt: Math.max(
            matchedConversation?.lastActivityAt ?? 0,
            operation.clientCreatedAt ?? Date.now(),
          ),
        });
        await savePersistedMessage({
          scopeKey,
          messageId: operation.messageId,
          operationId: operation.operationId,
          conversationId: targetConversationId,
          senderIdentityId: operation.senderIdentityId,
          senderDeviceId: operation.senderDeviceId,
          messageType: content.messageType,
          encryptedPayload: operation.encryptedPayload,
          text: content.text,
          clientCreatedAt: operation.clientCreatedAt ?? Date.now(),
          deliveryState: "DELIVERED",
          readAt: undefined,
          isMine,
        });
      }
      this.dispatchInboundOperation(operation);
      await markInboundOperationApplied(operation.operationId);
    } finally {
      this.processingInboundOperationIds.delete(operation.operationId);
    }
  }

  private async replayPendingInboundOperations(): Promise<void> {
    const pending = await pendingInboundOperations();
    for (const operation of pending) {
      await this.processInboundOperation(operation);
      this.acknowledge(
        operation.messageId,
        operation.senderIdentityId,
        operation.senderDeviceId,
        operation.operationId,
      );
    }
  }

  private clearTimers(): void {
    if (this.tokenTimer) clearTimeout(this.tokenTimer);
    if (this.reconnectTimer) clearTimeout(this.reconnectTimer);
    this.tokenTimer = null;
    this.reconnectTimer = null;
  }

  private getRealtimeToken(): Promise<RealtimeToken & { accessToken: string }> {
    if (this.renewalPromise) return this.renewalPromise;
    const deviceId = this.deviceId;
    if (!deviceId) {
      return Promise.reject(new Error("No hay un dispositivo Web registrado para Realtime."));
    }

    this.renewalController = new AbortController();
    const controller = this.renewalController;
    this.renewalPromise = (async () => {
      const tokenResponse = await fetch(
        WEB_DEVICE_REALTIME_TOKEN,
        {
          method: "POST",
          credentials: "same-origin",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ deviceId }),
          cache: "no-store",
          signal: AbortSignal.any([controller.signal, AbortSignal.timeout(10_000)]),
        },
      );
      const token = await readApiJson<RealtimeToken & { message?: string }>(
        tokenResponse,
        "Obtención del token Realtime",
      );
      if (!tokenResponse.ok || typeof token.accessToken !== "string") {
        throw new Error(
          token.message ?? `No se pudo obtener el token Realtime (HTTP ${tokenResponse.status}).`,
        );
      }
      return token as RealtimeToken & { accessToken: string };
    })();

    const renewalPromise = this.renewalPromise;
    const clearRenewal = () => {
      if (this.renewalController === controller) {
        this.renewalController = null;
        this.renewalPromise = null;
        this.renewalInProgress = false;
      }
    };
    void renewalPromise.then(clearRenewal, clearRenewal);
    return renewalPromise;
  }

  private scheduleTokenRenewal(expiresAt?: number): void {
    if (this.tokenTimer) clearTimeout(this.tokenTimer);
    this.tokenTimer = null;
    if (typeof expiresAt !== "number") return;
    const remainingSeconds = expiresAt - Math.floor(Date.now() / 1000);
    const delay = Math.max(5_000, (remainingSeconds - 30) * 1000);
    this.tokenTimer = setTimeout(() => {
      if (this.stopped) return;
      void this.renewAndReplaceSocket();
    }, delay);
  }

  private async renewAndReplaceSocket(): Promise<void> {
    if (this.stopped || this.renewalInProgress) return;
    this.renewalInProgress = true;
    if (this.reconnectTimer) clearTimeout(this.reconnectTimer);
    this.reconnectTimer = null;
    if (this.tokenTimer) clearTimeout(this.tokenTimer);
    this.tokenTimer = null;

    try {
      await this.getRealtimeToken();
      if (this.stopped) return;
      this.detachAndCloseSocket();
      this.socket = null;
      await this.connect();
    } catch {
      this.renewalInProgress = false;
      if (!this.stopped) this.scheduleReconnect();
    }
  }

  private scheduleReconnect(): void {
    if (this.reconnectTimer || this.stopped) return;
    const delay = Math.min(30_000, 1000 * 2 ** this.reconnectAttempt);
    this.reconnectAttempt += 1;
    this.reconnectTimer = setTimeout(() => {
      this.reconnectTimer = null;
      void this.connect();
    }, delay);
  }
}

let singleton: WebRealtimeClient | null = null;

export function getWebRealtimeClient(): WebRealtimeClient {
  if (!singleton) singleton = new WebRealtimeClient();
  return singleton;
}
