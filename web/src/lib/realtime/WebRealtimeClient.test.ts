import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { IDBFactory } from "fake-indexeddb";
import { webcrypto } from "node:crypto";
import { WebRealtimeClient } from "./WebRealtimeClient";
import {
  openRealtimeDatabase,
  pendingWebOperations,
  persistedConversations,
  persistedContactNames,
  persistedProfile,
  persistedMessages,
  putPersistedConversation,
} from "./WebOperationStore";
import {
  encodeBase64Url,
} from "./HistoryTransferProtocol";
import {
  profileAvatarManifestSigningBytes,
  profileAvatarPolicySigningBytes,
} from "./WebProfileProtocol";
import { sha256Hex } from "./HistoryTransferProtocol";

class MockWebSocket {
  static readonly CONNECTING = 0;
  static readonly OPEN = 1;
  static readonly CLOSING = 2;
  static readonly CLOSED = 3;
  static instances: MockWebSocket[] = [];
  readyState = MockWebSocket.CONNECTING;
  onopen: (() => void) | null = null;
  onmessage: ((event: { data: string }) => void) | null = null;
  onclose: (() => void) | null = null;
  onerror: (() => void) | null = null;
  close = vi.fn(() => {
    this.readyState = MockWebSocket.CLOSED;
  });
  send = vi.fn<(data: string) => boolean>(() => true);
  constructor(url: string, protocols: string[]) {
    void url;
    void protocols;
    MockWebSocket.instances.push(this);
  }
}

type TestableClient = {
  getRealtimeToken: () => Promise<{ accessToken: string; expiresAt: number }>;
  renewalInProgress: boolean;
  renewalPromise: Promise<{ accessToken: string; expiresAt: number }> | null;
  start: () => Promise<void>;
  socket: MockWebSocket | null;
  close: () => void;
  scheduleReconnect: () => void;
};

class MockCustomEvent<T> {
  constructor(
    readonly type: string,
    readonly init?: { detail?: T },
  ) {}

  get detail(): T | undefined {
    return this.init?.detail;
  }
}

async function seedDeviceKeyPair() {
  const database = await openRealtimeDatabase();
  await new Promise<void>((resolve, reject) => {
    const transaction = database.transaction("device-keys", "readwrite");
    transaction.objectStore("device-keys").put(
      { publicKey: {}, privateKey: {} },
      "ed25519",
    );
    transaction.oncomplete = () => {
      database.close();
      resolve();
    };
    transaction.onerror = () => {
      database.close();
      reject(transaction.error ?? new Error("No se pudo preparar la clave de prueba."));
    };
  });
}

function stubDeviceCrypto(signedMessages?: string[]) {
  const subtle = {
    generateKey: webcrypto.subtle.generateKey.bind(webcrypto.subtle),
    encrypt: webcrypto.subtle.encrypt.bind(webcrypto.subtle),
    decrypt: webcrypto.subtle.decrypt.bind(webcrypto.subtle),
    exportKey: vi.fn(async () => new Uint8Array(32).buffer),
    sign: vi.fn(async (
      _algorithm: AlgorithmIdentifier,
      _key: CryptoKey,
      data: BufferSource,
    ) => {
      signedMessages?.push(new TextDecoder().decode(data));
      return new Uint8Array(64).buffer;
    }),
  };
  vi.stubGlobal("crypto", {
    subtle,
    getRandomValues: webcrypto.getRandomValues.bind(webcrypto),
    randomUUID: webcrypto.randomUUID.bind(webcrypto),
  });
}

describe("WebRealtimeClient lifecycle", () => {
  beforeEach(() => {
    vi.stubGlobal("indexedDB", new IDBFactory());
    vi.stubGlobal("crypto", webcrypto);
    vi.stubGlobal("WebSocket", MockWebSocket);
    vi.stubGlobal("fetch", vi.fn());
    vi.stubGlobal("CustomEvent", MockCustomEvent);
    vi.stubGlobal("window", {
      location: {
        protocol: "http:",
        host: "localhost",
      },
      dispatchEvent: vi.fn(),
    });
  });

  afterEach(() => {
    const request = indexedDB.deleteDatabase("jchat-web-realtime");
    request.onerror = () => console.error("No se pudo limpiar IndexedDB de pruebas.");
    vi.unstubAllGlobals();
    vi.useRealTimers();
  });

  it("espera a que el WebSocket esté abierto antes de considerar conectado Realtime", async () => {
    const client = new WebRealtimeClient() as unknown as TestableClient;
    const socket = new MockWebSocket("ws://localhost/ws", []);
    Object.assign(client, { socket });
    const starting = client.start();
    let resolved = false;
    void starting.then(() => {
      resolved = true;
    });

    await Promise.resolve();
    expect(resolved).toBe(false);
    socket.readyState = MockWebSocket.OPEN;
    await expect(starting).resolves.toBeUndefined();
  });

  it("renueva solo la clave de firma revocada al volver a vincular el navegador", async () => {
    await seedDeviceKeyPair();
    const database = await openRealtimeDatabase();
    await new Promise<void>((resolve, reject) => {
      const transaction = database.transaction("device-keys", "readwrite");
      transaction.objectStore("device-keys").put({ preserved: true }, "history-aes-gcm-v1");
      transaction.oncomplete = () => {
        database.close();
        resolve();
      };
      transaction.onerror = () => {
        database.close();
        reject(transaction.error ?? new Error("No se pudo preparar la clave histórica."));
      };
    });

    const client = new WebRealtimeClient();
    const close = vi.spyOn(client, "close");
    const start = vi.spyOn(client, "start").mockResolvedValue();
    await client.rebindRevokedDevice();

    expect(close).toHaveBeenCalledOnce();
    expect(start).toHaveBeenCalledOnce();
    const verifyDatabase = await openRealtimeDatabase();
    let signingKeyResult: unknown;
    let historyKeyResult: unknown;
    await new Promise<void>((resolve, reject) => {
      const transaction = verifyDatabase.transaction("device-keys", "readonly");
      const store = transaction.objectStore("device-keys");
      const signingKey = store.get("ed25519");
      const historyKey = store.get("history-aes-gcm-v1");
      signingKey.onsuccess = () => {
        signingKeyResult = signingKey.result;
      };
      historyKey.onsuccess = () => {
        historyKeyResult = historyKey.result;
      };
      transaction.oncomplete = () => {
        verifyDatabase.close();
        resolve();
      };
      transaction.onerror = () => {
        verifyDatabase.close();
        reject(transaction.error ?? new Error("No se pudieron comprobar las claves."));
      };
    });
    expect(signingKeyResult).toBeUndefined();
    expect(historyKeyResult).toEqual({ preserved: true });
  });

  it("reutiliza una renovación JWT simultánea", async () => {
    let resolveFetch: ((value: Response) => void) | undefined;
    vi.mocked(fetch).mockImplementation(() => new Promise<Response>((resolve) => {
      resolveFetch = resolve;
    }));

    const client = new WebRealtimeClient() as unknown as TestableClient;
    Object.assign(client, { deviceId: "device-1" });

    const first = client.getRealtimeToken();
    const second = client.getRealtimeToken();
    expect(first).toBe(second);
    expect(fetch).toHaveBeenCalledTimes(1);
    expect(fetch).toHaveBeenCalledWith(
      "/api/identities/web-device/realtime-token",
      expect.objectContaining({
        method: "POST",
        credentials: "same-origin",
        body: JSON.stringify({ deviceId: "device-1" }),
      }),
    );

    resolveFetch?.(Response.json({
      accessToken: "jwt",
      expiresAt: Math.floor(Date.now() / 1000) + 300,
    }));

    await expect(first).resolves.toMatchObject({ accessToken: "jwt" });
  });

  it("reporta estado HTTP cuando el backend responde sin JSON", async () => {
    vi.mocked(fetch).mockResolvedValue(new Response(null, {
      status: 500,
      headers: { "Content-Type": "application/json" },
    }));
    const client = new WebRealtimeClient() as unknown as TestableClient;
    Object.assign(client, { deviceId: "device-1" });

    await expect(client.getRealtimeToken()).rejects.toThrow(
      "Obtención del token Realtime: el servidor devolvió una respuesta vacía (HTTP 500; Content-Type: application/json).",
    );
  });

  it("registra el dispositivo Web por la ruta Next que reenvía la sesión autenticada", async () => {
    await seedDeviceKeyPair();
    const signedMessages: string[] = [];
    stubDeviceCrypto(signedMessages);
    vi.mocked(fetch)
      .mockResolvedValueOnce(Response.json({
        registered: false,
        deviceId: "device-web",
        challengeId: "challenge-1",
        nonce: "nonce",
        expiresAt: Math.floor(Date.now() / 1000) + 60,
        userId: 1,
        identityId: "identity-1",
        sessionId: "session-1",
        serverId: "server-1",
      }))
      .mockResolvedValueOnce(Response.json({
        success: true,
        deviceId: "device-web",
      }));
    const client = new WebRealtimeClient() as unknown as {
      registerDevice: () => Promise<void>;
    };

    await client.registerDevice();

    expect(signedMessages).toHaveLength(1);
    expect(signedMessages[0]).toContain("session_id=session-1\n");
    expect(signedMessages[0]).toMatch(/device_public_key=[A-Za-z0-9_-]+\n$/);
    expect(fetch).toHaveBeenNthCalledWith(
      1,
      "/api/identities/web-device/register/request",
      expect.objectContaining({
        method: "POST",
        credentials: "same-origin",
      }),
    );
    expect(fetch).toHaveBeenNthCalledWith(
      2,
      "/api/identities/web-device/register/confirm",
      expect.objectContaining({
        method: "POST",
        credentials: "same-origin",
      }),
    );
  });

  it("muestra el HTTP status si el registro devuelve una respuesta vacía", async () => {
    await seedDeviceKeyPair();
    stubDeviceCrypto();
    vi.mocked(fetch).mockResolvedValue(new Response(null, {
      status: 500,
      headers: { "Content-Type": "application/json" },
    }));
    const client = new WebRealtimeClient() as unknown as {
      registerDevice: () => Promise<void>;
    };

    await expect(client.registerDevice()).rejects.toThrow(
      "Registro del dispositivo Web: el servidor devolvió una respuesta vacía (HTTP 500; Content-Type: application/json).",
    );
  });

  it("explica que el registro requiere una sesión Web autorizada ante HTTP 403", async () => {
    await seedDeviceKeyPair();
    stubDeviceCrypto();
    vi.mocked(fetch).mockResolvedValue(new Response(null, {
      status: 403,
      headers: { "Content-Type": "application/json" },
    }));
    const client = new WebRealtimeClient() as unknown as {
      registerDevice: () => Promise<void>;
    };

    await expect(client.registerDevice()).rejects.toThrow(
      "Registro Web rechazado (HTTP 403). La sesión debe ser de tipo WEB",
    );
  });

  it("comparte el registro del dispositivo en inicios simultáneos", async () => {
    let resolveRegistration: (() => void) | undefined;
    const registration = new Promise<void>((resolve) => {
      resolveRegistration = resolve;
    });
    const client = new WebRealtimeClient() as unknown as {
      start: () => Promise<void>;
      registerDevice: () => Promise<void>;
      connect: () => Promise<void>;
      close: () => void;
    };
    const registerDevice = vi.fn(() => registration);
    const connect = vi.fn(async () => {});
    Object.assign(client, { registerDevice, connect });

    const firstStart = client.start();
    client.close();
    const secondStart = client.start();

    expect(secondStart).toBe(firstStart);
    expect(registerDevice).toHaveBeenCalledOnce();
    resolveRegistration?.();
    await Promise.all([firstStart, secondStart]);
    expect(connect).toHaveBeenCalledOnce();
  });

  it("envía texto con los identificadores exactos de identidad y dispositivo", () => {
    vi.stubGlobal("crypto", {
      randomUUID: () => "00000000-0000-4000-8000-000000000001",
      subtle: webcrypto.subtle,
      getRandomValues: webcrypto.getRandomValues.bind(webcrypto),
    });
    const client = new WebRealtimeClient();
    const socket = new MockWebSocket("ws://test/ws", ["jchat.v1"]);
    socket.readyState = MockWebSocket.OPEN;
    Object.assign(client, { socket });

    expect(client.sendText(
      "identity-2",
      "device-android",
      "conversation-1",
      "Hola desde Web",
    )).toBe(true);

    const frame = JSON.parse(vi.mocked(socket.send).mock.calls[0][0]) as Record<string, unknown>;
    expect(frame.type).toBe("send");
    expect(frame.recipient_identity_id).toBe("identity-2");
    expect(frame.recipient_device_id).toBe("device-android");
    expect(frame.conversation_id).toBe("conversation-1");
    expect(frame.operation_id).toBe("00000000-0000-4000-8000-000000000001");
    expect(frame.kind).toBe("MESSAGE_CREATED");
  });

  it("aplica las actualizaciones de nombre recibidas por el mismo flujo Realtime", async () => {
    const client = new WebRealtimeClient();
    Object.assign(client, {
      deviceId: "device-web",
      registerDevice: vi.fn(async () => {}),
      getRealtimeToken: vi.fn(async () => ({
        accessToken: "test-token",
        expiresAt: Date.now() + 60_000,
        identityId: "identity-web",
        deviceId: "device-web",
      })),
    });
    await client.start();
    const socket = MockWebSocket.instances.at(-1);
    if (!socket) throw new Error("No se creó el WebSocket de prueba.");
    socket.readyState = MockWebSocket.OPEN;

    socket.onmessage?.({
      data: JSON.stringify({
        type: "profile_name_updated",
        owner_identity_id: "identity-android",
        owner_identity_ref: `jchat:identity:v1:ed25519-sha256:${"A".repeat(43)}`,
        owner_user_id: "42",
        username: "nombre_nuevo",
        updated_at: 1_700_000_000_000,
      }),
    });

    expect(window.dispatchEvent).toHaveBeenCalledWith(
      expect.objectContaining({
        type: "jchat:profile-name-updated",
        detail: expect.objectContaining({ username: "nombre_nuevo" }),
      }),
    );
  });

  it("solicita y persiste los nombres guardados solo para la identidad vinculada", async () => {
    const identityId = "00000000-0000-4000-8000-000000000001";
    const deviceId = "00000000-0000-4000-8000-000000000002";
    const contactIdentityId = "00000000-0000-4000-8000-000000000003";
    const unnamedContactIdentityId = "00000000-0000-4000-8000-000000000004";
    const contactIdentityRef = `jchat:identity:v1:ed25519-sha256:${"A".repeat(43)}`;
    const unnamedContactIdentityRef = `jchat:identity:v1:ed25519-sha256:${"B".repeat(43)}`;
    const requestId = "00000000-0000-4000-8000-000000000004";
    const client = new WebRealtimeClient();
    Object.assign(client, {
      deviceId,
      identityRef: `jchat:identity:v1:ed25519-sha256:${"Z".repeat(43)}`,
      registerDevice: vi.fn(async () => {}),
      getRealtimeToken: vi.fn(async () => ({
        accessToken: "test-token",
        expiresAt: Date.now() + 60_000,
        identityId,
        deviceId,
      })),
    });
    await client.start();
    const socket = MockWebSocket.instances.at(-1);
    if (!socket) throw new Error("No se creó el WebSocket de prueba.");
    socket.readyState = MockWebSocket.OPEN;

    expect(client.requestContactNamesSync()).toBe(true);
    expect(JSON.parse(socket.send.mock.calls[0][0])).toEqual({
      type: "contact_names_sync_request",
      request_id: expect.any(String),
    });

    socket.onmessage?.({
      data: JSON.stringify({
        type: "contact_names_sync_state",
        request_id: requestId,
        owner_identity_id: identityId,
        contacts: [{
          contact_identity_id: contactIdentityId,
          contact_identity_ref: contactIdentityRef,
          local_name: "Mi contacto",
        }, {
          contact_identity_id: unnamedContactIdentityId,
          contact_identity_ref: unnamedContactIdentityRef,
          local_name: null,
        }],
      }),
    });

    await vi.waitFor(async () => {
      expect(await persistedContactNames(`${identityId}:${deviceId}`)).toEqual([{
        scopeKey: `${identityId}:${deviceId}`,
        contactIdentityId,
        contactIdentityRef,
        localName: "Mi contacto",
      }, {
        scopeKey: `${identityId}:${deviceId}`,
        contactIdentityId: unnamedContactIdentityId,
        contactIdentityRef: unnamedContactIdentityRef,
        localName: null,
      }]);
    });
    expect(window.dispatchEvent).toHaveBeenCalledWith(
      expect.objectContaining({
        type: "jchat:contact-names-updated",
        detail: expect.objectContaining({
          ownerIdentityId: identityId,
          contacts: [{
            contactIdentityId,
            contactIdentityRef,
            localName: "Mi contacto",
          }, {
            contactIdentityId: unnamedContactIdentityId,
            contactIdentityRef: unnamedContactIdentityRef,
            localName: null,
          }],
        }),
      }),
    );
    await vi.waitFor(() => expect(socket.send).toHaveBeenCalledTimes(3));
    expect(socket.send.mock.calls.slice(1).map(([payload]) => JSON.parse(payload))).toEqual([{
      type: "profile_avatar_sync_request",
      request_id: expect.any(String),
      owner_identity_ref: contactIdentityRef,
      known_version: 0,
      known_manifest_hash: "",
    }, {
      type: "profile_avatar_sync_request",
      request_id: expect.any(String),
      owner_identity_ref: unnamedContactIdentityRef,
      known_version: 0,
      known_manifest_hash: "",
    }]);
  });

  it("solicita al dispositivo Android el avatar actualizado de un perfil", async () => {
    const client = new WebRealtimeClient();
    const socket = new MockWebSocket("ws://test/ws", ["jchat.v1"]);
    socket.readyState = MockWebSocket.OPEN;
    Object.assign(client, {
      socket,
      identityId: "identity-web",
      identityRef: `jchat:identity:v1:ed25519-sha256:${"A".repeat(43)}`,
      deviceId: "device-web",
    });

    await client.requestProfileAvatarSync(
      `jchat:identity:v1:ed25519-sha256:${"B".repeat(43)}`,
      3,
      "a".repeat(64),
    );

    const frame = JSON.parse(vi.mocked(socket.send).mock.calls[0][0]) as Record<string, unknown>;
    expect(frame).toMatchObject({
      type: "profile_avatar_sync_request",
      owner_identity_ref: `jchat:identity:v1:ed25519-sha256:${"B".repeat(43)}`,
      known_version: 3,
      known_manifest_hash: "a".repeat(64),
    });
  });

  it("verifica y guarda la foto firmada que devuelve el dispositivo Android", async () => {
    const ownerIdentityId = "00000000-0000-4000-8000-000000000001";
    const ownerDeviceId = "00000000-0000-4000-8000-000000000002";
    const receiverIdentityId = "00000000-0000-4000-8000-000000000003";
    const receiverDeviceId = "00000000-0000-4000-8000-000000000004";
    const ownerRef = `jchat:identity:v1:ed25519-sha256:${"A".repeat(43)}`;
    const receiverRef = `jchat:identity:v1:ed25519-sha256:${"B".repeat(43)}`;
    const imageBytes = new Uint8Array([0xff, 0xd8, 0xff, 0x11, 0xff, 0xd9]);
    const keyPair = await webcrypto.subtle.generateKey(
      { name: "Ed25519" },
      true,
      ["sign", "verify"],
    ) as CryptoKeyPair;
    const publicKeyBytes = new Uint8Array(
      await webcrypto.subtle.exportKey("raw", keyPair.publicKey),
    );
    const keyDomain = new TextEncoder().encode("JCHAT:DEVICE-KEY-ID:V1\0");
    const keyMaterial = new Uint8Array(keyDomain.length + publicKeyBytes.length);
    keyMaterial.set(keyDomain);
    keyMaterial.set(publicKeyBytes, keyDomain.length);
    const signingKeyId = `dk1:${encodeBase64Url(
      new Uint8Array(await webcrypto.subtle.digest("SHA-256", keyMaterial)),
    )}`;
    const manifest = {
      identity_ref: ownerRef,
      avatar_version: 1,
      update_id: "00000000-0000-4000-8000-000000000005",
      previous_manifest_hash: "",
      status: "AVAILABLE" as const,
      image_sha256: await sha256Hex(imageBytes),
      image_size_bytes: imageBytes.length,
      mime_type: "image/jpeg",
      updated_at: 1_700_000_000_000,
      signing_device_id: ownerDeviceId,
      signing_key_id: signingKeyId,
    };
    const policy = {
      owner_identity_ref: ownerRef,
      policy_version: 1,
      previous_policy_hash: "",
      privacy_mode: "TLS_ONLY",
      recipient_identity_refs: [receiverRef],
      signing_device_id: ownerDeviceId,
      signing_key_id: signingKeyId,
    };
    const signature = encodeBase64Url(new Uint8Array(await webcrypto.subtle.sign(
      { name: "Ed25519" },
      keyPair.privateKey,
      profileAvatarManifestSigningBytes(manifest),
    )));
    const policySignature = encodeBase64Url(new Uint8Array(await webcrypto.subtle.sign(
      { name: "Ed25519" },
      keyPair.privateKey,
      profileAvatarPolicySigningBytes(policy),
    )));
    vi.mocked(fetch).mockResolvedValueOnce(new Response(JSON.stringify({
      identityId: ownerIdentityId,
      identityRef: ownerRef,
      activeDevices: [{
        deviceId: ownerDeviceId,
        signingPublicKey: encodeBase64Url(publicKeyBytes),
      }],
    }), { status: 200 }));

    const client = new WebRealtimeClient();
    Object.assign(client, {
      deviceId: receiverDeviceId,
      registerDevice: vi.fn(async () => {}),
      getRealtimeToken: vi.fn(async () => ({
        accessToken: "test-token",
        expiresAt: Date.now() + 60_000,
        identityId: receiverIdentityId,
        deviceId: receiverDeviceId,
      })),
    });
    client.setIdentityRef(receiverRef);
    await client.start();
    const socket = MockWebSocket.instances.at(-1);
    if (!socket) throw new Error("No se creó el WebSocket de prueba.");
    socket.readyState = MockWebSocket.OPEN;
    const requestId = await client.requestProfileAvatarSync(ownerRef);

    socket.onmessage?.({
      data: JSON.stringify({
        type: "profile_avatar_state",
        request_id: requestId,
        owner_identity_id: ownerIdentityId,
        owner_user_id: "42",
        manifest,
        signature,
        policy,
        policy_signature: policySignature,
        image_bytes: encodeBase64Url(imageBytes),
      }),
    });

    await vi.waitFor(async () => {
      const profile = await persistedProfile(
        `${receiverIdentityId}:${receiverDeviceId}`,
        ownerIdentityId,
      );
      expect(profile?.avatarDataUrl).toBe(
        `data:image/jpeg;base64,${Buffer.from(imageBytes).toString("base64")}`,
      );
      expect(profile?.avatarVersion).toBe(1);
    });
  });

  it("mantiene los metadatos del chat y envía el mensaje al destinatario", async () => {
    vi.stubGlobal("crypto", {
      randomUUID: vi.fn()
        .mockReturnValueOnce("00000000-0000-4000-8000-000000000031"),
      subtle: webcrypto.subtle,
      getRandomValues: webcrypto.getRandomValues.bind(webcrypto),
    });
    const client = new WebRealtimeClient();
    const socket = new MockWebSocket("ws://test/ws", ["jchat.v1"]);
    socket.readyState = MockWebSocket.OPEN;
    Object.assign(client, {
      identityId: "identity-1",
      deviceId: "device-web",
      socket,
    });
    await putPersistedConversation({
      scopeKey: "identity-1:device-web",
      conversationId: "direct:alice",
      canonicalConversationId: "direct:alice",
      kind: "DIRECT",
      title: "Alice Pérez",
      localIdentityId: "identity-1",
      peerIdentityId: "identity-2",
      peerDeviceId: "device-alice",
      serverOrigin: "https://chat.example",
      members: ["identity-1", "identity-2"],
      lastActivityAt: 100,
    });

    await client.queueText(
      "identity-2",
      "device-alice",
      "direct:alice",
      "Hola desde Web",
    );

    const frames = vi.mocked(socket.send).mock.calls
      .map(([frame]) => JSON.parse(frame) as Record<string, unknown>);
    expect(frames).toHaveLength(1);
    expect(frames[0]).toMatchObject({
      recipient_identity_id: "identity-2",
      recipient_device_id: "device-alice",
      message_id: "00000000-0000-4000-8000-000000000031",
      operation_id: "00000000-0000-4000-8000-000000000031",
    });
    expect(await pendingWebOperations()).toHaveLength(1);
    await expect(persistedConversations("identity-1:device-web")).resolves.toEqual([
      expect.objectContaining({
        title: "Alice Pérez",
        peerIdentityId: "identity-2",
        members: ["identity-1", "identity-2"],
      }),
    ]);
  });

  it("envía READ con el mismo operation_id y el remitente exacto", () => {
    const client = new WebRealtimeClient();
    const socket = new MockWebSocket("ws://test/ws", ["jchat.v1"]);
    socket.readyState = MockWebSocket.OPEN;
    Object.assign(client, { socket });

    expect(client.markRead(
      "00000000-0000-4000-8000-000000000001",
      "identity-1",
      "device-1",
      "00000000-0000-4000-8000-000000000009",
    )).toBe(true);

    const frame = JSON.parse(vi.mocked(socket.send).mock.calls[0][0]) as Record<string, unknown>;
    expect(frame.type).toBe("read");
    expect(frame.operation_id).toBe("00000000-0000-4000-8000-000000000009");
    expect(frame.sender_identity_id).toBe("identity-1");
    expect(frame.sender_device_id).toBe("device-1");
  });

  it("reintenta tras recrear el cliente con el mismo operation_id persistido", async () => {
    vi.stubGlobal("crypto", {
      randomUUID: () => "00000000-0000-4000-8000-000000000099",
      subtle: webcrypto.subtle,
      getRandomValues: webcrypto.getRandomValues.bind(webcrypto),
    });
    const firstClient = new WebRealtimeClient();
    const queued = await firstClient.queueText(
      "identity-2",
      "device-android",
      "conversation-1",
      "Mensaje pendiente",
    );
    expect(queued?.operationId).toBe("00000000-0000-4000-8000-000000000099");
    firstClient.close();

    vi.mocked(fetch).mockImplementation(async () => Response.json({
      accessToken: "jwt",
      expiresAt: Math.floor(Date.now() / 1000) + 300,
    }));
    MockWebSocket.instances = [];
    const restartedClient = new WebRealtimeClient() as unknown as {
      deviceId: string;
      connect: () => Promise<void>;
    };
    restartedClient.deviceId = "device-web";
    await restartedClient.connect();
    const socket = MockWebSocket.instances.at(-1);
    expect(socket).toBeDefined();
    if (!socket) return;
    socket.readyState = MockWebSocket.OPEN;
    socket.onopen?.();
    await vi.waitFor(() => expect(socket.send).toHaveBeenCalledOnce());

    const frame = JSON.parse(vi.mocked(socket.send).mock.calls[0][0]) as Record<string, unknown>;
    expect(frame.operation_id).toBe(queued?.operationId);
    expect(frame.message_id).toBe(queued?.messageId);
    expect(frame.encrypted_payload).toBe(queued?.encryptedPayload);
  });

  it("ACKs redelivery but applies an already persisted operation only once", async () => {
    vi.mocked(fetch).mockImplementation(async () => Response.json({
      accessToken: "jwt",
      expiresAt: Math.floor(Date.now() / 1000) + 300,
    }));
    MockWebSocket.instances = [];
    const firstClient = new WebRealtimeClient() as unknown as {
      deviceId: string;
      connect: () => Promise<void>;
      close: () => void;
    };
    firstClient.deviceId = "device-web";
    await firstClient.connect();
    const firstSocket = MockWebSocket.instances.at(-1);
    expect(firstSocket).toBeDefined();
    if (!firstSocket) return;
    firstSocket.readyState = MockWebSocket.OPEN;
    firstSocket.onopen?.();
    const delivery = JSON.stringify({
      type: "delivery",
      message_id: "00000000-0000-4000-8000-000000000010",
      operation_id: "00000000-0000-4000-8000-000000000011",
      conversation_id: "direct:v1:conversation",
      sender_identity_id: "identity-1",
      sender_device_id: "device-android",
      encrypted_payload: "SG9sYQ",
      client_created_at: 123,
    });
    firstSocket.onmessage?.({ data: delivery });
    await vi.waitFor(() => {
      expect(window.dispatchEvent).toHaveBeenCalledOnce();
    });
    firstClient.close();

    const secondClient = new WebRealtimeClient() as unknown as {
      deviceId: string;
      connect: () => Promise<void>;
      close: () => void;
    };
    secondClient.deviceId = "device-web";
    await secondClient.connect();
    const secondSocket = MockWebSocket.instances.at(-1);
    expect(secondSocket).toBeDefined();
    if (!secondSocket) return;
    secondSocket.readyState = MockWebSocket.OPEN;
    secondSocket.onopen?.();
    secondSocket.onmessage?.({ data: delivery });
    await vi.waitFor(() => {
      expect(secondSocket.send).toHaveBeenCalledOnce();
    });

    expect(window.dispatchEvent).toHaveBeenCalledOnce();
    const acknowledgment = JSON.parse(
      vi.mocked(secondSocket.send).mock.calls[0][0],
    ) as Record<string, unknown>;
    expect(acknowledgment.type).toBe("acknowledgment");
    expect(acknowledgment.operation_id).toBe("00000000-0000-4000-8000-000000000011");
    secondClient.close();
  });

  it("persists Android-originated self-sync as a sent message without replacing conversation metadata", async () => {
    const scopeKey = "identity-1:device-web";
    await putPersistedConversation({
      scopeKey,
      conversationId: "direct:v1:conversation",
      canonicalConversationId: "direct:v1:conversation",
      kind: "DIRECT",
      title: "Alice y Bob",
      localIdentityId: "identity-1",
      peerIdentityId: "identity-2",
      peerDeviceId: "device-peer",
      serverOrigin: "https://chat.example",
      members: ["identity-1", "identity-2"],
      lastActivityAt: 100,
    });

    const client = new WebRealtimeClient() as unknown as {
      identityId: string;
      deviceId: string;
      processInboundOperation: (operation: {
        operationId: string;
        messageId: string;
        conversationId: string;
        senderIdentityId: string;
        senderDeviceId: string;
        encryptedPayload: string;
        clientCreatedAt: number;
      }) => Promise<void>;
    };
    Object.assign(client, { identityId: "identity-1", deviceId: "device-web" });
    await client.processInboundOperation({
      operationId: "00000000-0000-4000-8000-000000000021",
      messageId: "00000000-0000-4000-8000-000000000020",
      conversationId: "direct:v1:conversation",
      senderIdentityId: "identity-1",
      senderDeviceId: "device-android",
      encryptedPayload: "SG9sYQ",
      clientCreatedAt: 200,
    });

    const messages = await persistedMessages(scopeKey, "direct:v1:conversation");
    const conversations = await persistedConversations(scopeKey);
    expect(messages).toEqual([
      expect.objectContaining({ text: "Hola", isMine: true }),
    ]);
    expect(conversations).toEqual([
      expect.objectContaining({
        title: "Alice y Bob",
        peerIdentityId: "identity-2",
        lastActivityAt: 200,
      }),
    ]);
  });

  it("places a peer message in the existing chat when its conversation ID differs", async () => {
    const scopeKey = "identity-1:device-web";
    await putPersistedConversation({
      scopeKey,
      conversationId: "direct:alice-local",
      canonicalConversationId: "direct:alice-local",
      kind: "DIRECT",
      title: "Alice Pérez",
      localIdentityId: "identity-1",
      peerIdentityId: "identity-2",
      peerDeviceId: "device-alice",
      serverOrigin: "https://chat.example",
      members: ["identity-1", "identity-2"],
      lastActivityAt: 100,
    });
    const client = new WebRealtimeClient() as unknown as {
      identityId: string;
      deviceId: string;
      processInboundOperation: (operation: {
        operationId: string;
        messageId: string;
        conversationId: string;
        senderIdentityId: string;
        senderDeviceId: string;
        encryptedPayload: string;
        clientCreatedAt: number;
      }) => Promise<void>;
    };
    Object.assign(client, { identityId: "identity-1", deviceId: "device-web" });

    await client.processInboundOperation({
      operationId: "00000000-0000-4000-8000-000000000041",
      messageId: "00000000-0000-4000-8000-000000000042",
      conversationId: "direct:alice-remote",
      senderIdentityId: "identity-2",
      senderDeviceId: "device-alice",
      encryptedPayload: "SG9sYQ",
      clientCreatedAt: 200,
    });

    await expect(persistedMessages(scopeKey, "direct:alice-local")).resolves.toEqual([
      expect.objectContaining({ text: "Hola", isMine: false }),
    ]);
    await expect(persistedMessages(scopeKey, "direct:alice-remote")).resolves.toEqual([]);
    await expect(persistedConversations(scopeKey)).resolves.toEqual([
      expect.objectContaining({ conversationId: "direct:alice-local", title: "Alice Pérez" }),
    ]);
  });

  it("close cancela timers y desconecta la instancia activa", () => {
    vi.useFakeTimers();
    const client = new WebRealtimeClient();
    const socket = new MockWebSocket("ws://test/ws", ["jchat.v1"]);
    Object.assign(client, { socket });

    client.close();

    expect(socket.close).toHaveBeenCalledOnce();
    expect(socket.onopen).toBeNull();
    expect(socket.onmessage).toBeNull();
    expect(socket.onclose).toBeNull();
  });

  it("no crea una reconexión si el cliente fue cerrado", () => {
    vi.useFakeTimers();
    const client = new WebRealtimeClient() as unknown as TestableClient;
    const scheduleReconnect = client.scheduleReconnect;

    client.close();
    scheduleReconnect.call(client);

    expect(vi.getTimerCount()).toBe(0);
  });

  it("una revocación confirmada detiene reconexiones y cierre manual no reconecta", () => {
    vi.useFakeTimers();
    vi.mocked(fetch).mockResolvedValue(Response.json({
      accessToken: "jwt",
      expiresAt: Math.floor(Date.now() / 1000) + 300,
    }));
    MockWebSocket.instances = [];
    const client = new WebRealtimeClient() as unknown as {
      deviceId: string;
      stopped: boolean;
      connect: () => Promise<void>;
      close: () => void;
    };
    client.deviceId = "device-1";

    return client.connect().then(() => {
      const socket = MockWebSocket.instances.at(-1);
      expect(socket).toBeDefined();
      socket?.onmessage?.({ data: JSON.stringify({ type: "device_revoked" }) });
      expect(socket?.readyState).toBe(MockWebSocket.CLOSED);
      expect(vi.getTimerCount()).toBe(0);
      expect(window.dispatchEvent).toHaveBeenCalledWith(
        expect.objectContaining({ type: "jchat:device-revoked" }),
      );
      client.close();
      expect(socket?.close).toHaveBeenCalled();
    });
  });
});
