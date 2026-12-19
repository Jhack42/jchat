"use client";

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

const DB_NAME = "jchat-web-realtime";
const STORE_NAME = "device-keys";
const KEY_NAME = "ed25519";

function base64Url(bytes: ArrayBuffer | Uint8Array): string {
  const view = bytes instanceof Uint8Array ? bytes : new Uint8Array(bytes);
  let binary = "";
  for (const byte of view) binary += String.fromCharCode(byte);
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
}

async function openKeyDatabase(): Promise<IDBDatabase> {
  return new Promise((resolve, reject) => {
    const request = indexedDB.open(DB_NAME, 1);
    request.onupgradeneeded = () => {
      if (!request.result.objectStoreNames.contains(STORE_NAME)) {
        request.result.createObjectStore(STORE_NAME);
      }
    };
    request.onsuccess = () => resolve(request.result);
    request.onerror = () => reject(request.error ?? new Error("No se pudo abrir IndexedDB."));
  });
}

async function loadKeyPair(): Promise<CryptoKeyPair | null> {
  const database = await openKeyDatabase();
  return new Promise((resolve, reject) => {
    const transaction = database.transaction(STORE_NAME, "readonly");
    const request = transaction.objectStore(STORE_NAME).get(KEY_NAME);
    request.onsuccess = () => resolve(request.result ?? null);
    request.onerror = () => reject(request.error ?? new Error("No se pudo leer la clave Web."));
  });
}

async function saveKeyPair(keyPair: CryptoKeyPair): Promise<void> {
  const database = await openKeyDatabase();
  return new Promise((resolve, reject) => {
    const transaction = database.transaction(STORE_NAME, "readwrite");
    transaction.objectStore(STORE_NAME).put(keyPair, KEY_NAME);
    transaction.oncomplete = () => resolve();
    transaction.onerror = () => reject(transaction.error ?? new Error("No se pudo guardar la clave Web."));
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
  private reconnectAttempt = 0;
  private stopped = false;
  private deviceId: string | null = null;
  private identityId: string | null = null;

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

  async start(): Promise<void> {
    if (this.socket?.readyState === WebSocket.OPEN
      || this.socket?.readyState === WebSocket.CONNECTING) {
      return;
    }
    this.stopped = false;
    await this.registerDevice();
    await this.connect();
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
    const requestResponse = await fetch("/api/identities/web-device/register/request", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        signingPublicKey,
        deviceName: "Navegador web",
      }),
      cache: "no-store",
    });
    const challenge = await requestResponse.json() as WebDeviceChallenge & { message?: string };
    if (!requestResponse.ok) {
      throw new Error(challenge.message ?? "No se pudo registrar el dispositivo Web.");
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
    const confirmResponse = await fetch("/api/identities/web-device/register/confirm", {
      method: "POST",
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
    });
    const confirmed = await confirmResponse.json() as { success?: boolean; deviceId?: string; message?: string };
    if (!confirmResponse.ok || confirmed.success !== true || typeof confirmed.deviceId !== "string") {
      throw new Error(confirmed.message ?? "No se pudo confirmar el dispositivo Web.");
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
    };
    socket.onmessage = (event) => {
      if (this.socket !== socket || generation !== this.socketGeneration) return;
      try {
        const parsed = JSON.parse(event.data) as { type?: string };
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
            this.acknowledge(
              delivery.message_id,
              delivery.sender_identity_id,
              delivery.sender_device_id,
              delivery.operation_id,
            );
            if (typeof window !== "undefined" && typeof CustomEvent !== "undefined") {
              window.dispatchEvent(new CustomEvent("jchat:realtime-message", {
                detail: delivery,
              }));
            }
          }
        }
      } catch {
        return;
      }
    };
    socket.onclose = () => {
      if (this.socket !== socket || generation !== this.socketGeneration) return;
      this.socket = null;
      socket.onopen = null;
      socket.onmessage = null;
      socket.onerror = null;
      if (this.stopped) return;
      if (this.renewalInProgress) return;
      this.scheduleReconnect();
    };
    socket.onerror = () => socket.close();
  }

  private clearTimers(): void {
    if (this.tokenTimer) clearTimeout(this.tokenTimer);
    if (this.reconnectTimer) clearTimeout(this.reconnectTimer);
    this.tokenTimer = null;
    this.reconnectTimer = null;
  }

  private getRealtimeToken(): Promise<RealtimeToken & { accessToken: string }> {
    if (this.renewalPromise) return this.renewalPromise;

    this.renewalController = new AbortController();
    const controller = this.renewalController;
    this.renewalPromise = (async () => {
      const tokenResponse = await fetch(
        "/api/identities/web-device/realtime-token",
        {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ deviceId: this.deviceId }),
          cache: "no-store",
          signal: AbortSignal.any([controller.signal, AbortSignal.timeout(10_000)]),
        },
      );
      const token = await tokenResponse.json() as RealtimeToken & { message?: string };
      if (!tokenResponse.ok || typeof token.accessToken !== "string") {
        throw new Error(token.message ?? "No se pudo obtener el token Realtime.");
      }
      return token as RealtimeToken & { accessToken: string };
    })();

    void this.renewalPromise.finally(() => {
      if (this.renewalController === controller) {
        this.renewalController = null;
      }
      this.renewalPromise = null;
      this.renewalInProgress = false;
    });
    return this.renewalPromise;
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
