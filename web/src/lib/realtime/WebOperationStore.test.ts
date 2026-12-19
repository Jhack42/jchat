import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { IDBFactory } from "fake-indexeddb";
import {
  markInboundOperationApplied,
  openRealtimeDatabase,
  pendingInboundOperations,
  pendingWebOperations,
  putPendingWebOperation,
  saveInboundOperation,
} from "./WebOperationStore";

const DATABASE_NAME = "jchat-web-realtime";

async function deleteDatabase(): Promise<void> {
  await new Promise<void>((resolve, reject) => {
    const request = indexedDB.deleteDatabase(DATABASE_NAME);
    request.onsuccess = () => resolve();
    request.onerror = () => reject(request.error);
    request.onblocked = () => reject(new Error("La eliminación de IndexedDB quedó bloqueada."));
  });
}

describe("Web operation persistence", () => {
  beforeEach(() => {
    vi.stubGlobal("indexedDB", new IDBFactory());
  });

  afterEach(async () => {
    await deleteDatabase();
    vi.unstubAllGlobals();
  });

  it("upgrades the existing device-key database without deleting its records", async () => {
    await new Promise<void>((resolve, reject) => {
      const request = indexedDB.open(DATABASE_NAME, 1);
      request.onupgradeneeded = () => request.result.createObjectStore("device-keys");
      request.onsuccess = () => {
        const database = request.result;
        const transaction = database.transaction("device-keys", "readwrite");
        transaction.objectStore("device-keys").put("existing-key", "ed25519");
        transaction.oncomplete = () => {
          database.close();
          resolve();
        };
        transaction.onerror = () => reject(transaction.error);
      };
      request.onerror = () => reject(request.error);
    });

    const database = await openRealtimeDatabase();
    expect(database.objectStoreNames.contains("device-keys")).toBe(true);
    expect(database.objectStoreNames.contains("inbound-operations")).toBe(true);
    expect(database.objectStoreNames.contains("outbound-operations")).toBe(true);
    const retainedValue = await new Promise((resolve, reject) => {
      const request = database.transaction("device-keys").objectStore("device-keys").get("ed25519");
      request.onsuccess = () => resolve(request.result);
      request.onerror = () => reject(request.error);
    });
    expect(retainedValue).toBe("existing-key");
    database.close();
  });

  it("rejects duplicate operation IDs persistently and replays interrupted receipts", async () => {
    const receipt = {
      operationId: "operation-1",
      messageId: "message-1",
      conversationId: "direct:v1:conversation",
      senderIdentityId: "identity-1",
      senderDeviceId: "device-1",
      encryptedPayload: "SG9sYQ",
      clientCreatedAt: 123,
    };

    await expect(saveInboundOperation(receipt)).resolves.toBe("new");
    await expect(saveInboundOperation(receipt)).resolves.toBe("pending");
    expect(await pendingInboundOperations()).toEqual([
      expect.objectContaining({ ...receipt, status: "RECEIVED" }),
    ]);

    await markInboundOperationApplied(receipt.operationId);
    await expect(saveInboundOperation(receipt)).resolves.toBe("applied");
    expect(await pendingInboundOperations()).toEqual([]);
  });

  it("preserves one pending outbox operation ID and payload across database reopen", async () => {
    const operation = {
      operationId: "operation-stable",
      messageId: "message-stable",
      conversationId: "direct:v1:conversation",
      recipientIdentityId: "identity-2",
      recipientDeviceId: "device-web",
      encryptedPayload: "cGVuZGllbnRl",
      clientCreatedAt: 456,
      senderSequence: 456,
    };

    await putPendingWebOperation(operation);
    const pending = await pendingWebOperations();
    expect(pending).toEqual([operation]);
    expect(pending[0].operationId).toBe(operation.operationId);
    expect(pending[0].encryptedPayload).toBe(operation.encryptedPayload);
  });
});
