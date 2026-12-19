import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { WebRealtimeClient } from "./WebRealtimeClient";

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
  send = vi.fn((_data: string) => true);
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
  close: () => void;
  scheduleReconnect: () => void;
};

describe("WebRealtimeClient lifecycle", () => {
  beforeEach(() => {
    vi.stubGlobal("WebSocket", MockWebSocket);
    vi.stubGlobal("fetch", vi.fn());
    vi.stubGlobal("window", {
      location: {
        protocol: "http:",
        host: "localhost",
      },
      dispatchEvent: vi.fn(),
    });
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    vi.useRealTimers();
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

    resolveFetch?.(Response.json({
      accessToken: "jwt",
      expiresAt: Math.floor(Date.now() / 1000) + 300,
    }));

    await expect(first).resolves.toMatchObject({ accessToken: "jwt" });
  });

  it("envía texto con los identificadores exactos de identidad y dispositivo", () => {
    vi.stubGlobal("crypto", {
      randomUUID: () => "00000000-0000-4000-8000-000000000001",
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
