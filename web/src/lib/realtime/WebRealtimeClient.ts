"use client";

import {
  markInboundOperationApplied,
  openRealtimeDatabase,
  pendingInboundOperations,
  pendingWebOperations,
  putPendingWebOperation,
  removePendingWebOperation,
  saveInboundOperation,
  type PendingWebOperation,
} from "./WebOperationStore";
import { readApiJson } from "../apiResponse";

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
const BACKEND_API_PREFIX = "/bak/api/identities";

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
  private readonly inFlightOperationIds = new Set<string>();
  private readonly operationRetryTimers = new Map<string, ReturnType<typeof setTimeout>>();
  private readonly processingInboundOperationIds = new Set<string>();

  getDeviceId(): string | null {
    return this.deviceId;
  }

  getIdentityId(): string | null {
    return this.identityId;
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
    if (this.socket?.readyState === WebSocket.OPEN
      || this.socket?.readyState === WebSocket.CONNECTING) {
      return Promise.resolve();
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

  close(): void {
    this.stopped = true;
    this.socketGeneration += 1;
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
      `${BACKEND_API_PREFIX}/devices/web/register/request`,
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
    const challenge = await readApiJson<WebDeviceChallenge & { message?: string }>(
      requestResponse,
      "Registro del dispositivo Web",
    );
    if (!requestResponse.ok) {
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
    ].join("\n");
    const confirmResponse = await fetch(
      `${BACKEND_API_PREFIX}/devices/web/register/confirm`,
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
      void this.retryPendingOperations().catch((error: unknown) => {
        console.error("[JChat realtime] No se pudieron reintentar operaciones pendientes.", error);
      });
      void this.replayPendingInboundOperations().catch((error: unknown) => {
        console.error("[JChat realtime] No se pudieron recuperar operaciones entrantes.", error);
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
          };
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
              this.acknowledge(
                delivery.message_id,
                delivery.sender_identity_id,
                delivery.sender_device_id,
                operationId,
              );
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
      socket.onopen = null;
      socket.onmessage = null;
      socket.onerror = null;
      if (this.stopped) return;
      if (this.renewalInProgress) return;
      this.scheduleReconnect();
    };
    socket.onerror = () => socket.close();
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
        `${BACKEND_API_PREFIX}/devices/${encodeURIComponent(deviceId)}/realtime-token`,
        {
          method: "POST",
          credentials: "same-origin",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({}),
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
