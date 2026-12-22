import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { IDBFactory, IDBKeyRange } from "fake-indexeddb";
import { webcrypto } from "node:crypto";
import {
  beginHistoryTransfer,
  cleanupExpiredHistoryTransfers,
  finalizeHistoryTransfer,
  hasCompletedHistoryTransfer,
  historyTransfer,
  markInboundOperationApplied,
  openRealtimeDatabase,
  pendingInboundOperations,
  pendingWebOperations,
  persistedContactNames,
  persistedHistoryBlocks,
  persistedMessages,
  persistHistoryBlock,
  putPersistedConversation,
  putPendingWebOperation,
  replacePersistedContactNames,
  saveInboundOperation,
  savePersistedMessage,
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
    vi.stubGlobal("IDBKeyRange", IDBKeyRange);
    vi.stubGlobal("crypto", webcrypto);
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

  it("replaces a contact-name snapshot without affecting another linked identity", async () => {
    const firstScope = "identity-1:device-1";
    const secondScope = "identity-2:device-2";
    const firstContact = "00000000-0000-4000-8000-000000000001";
    const secondContact = "00000000-0000-4000-8000-000000000002";
    const firstContactRef = `jchat:identity:v1:ed25519-sha256:${"A".repeat(43)}`;
    const secondContactRef = `jchat:identity:v1:ed25519-sha256:${"B".repeat(43)}`;
    await replacePersistedContactNames(firstScope, [{
      contactIdentityId: firstContact,
      contactIdentityRef: firstContactRef,
      localName: "Nombre anterior",
    }]);
    await replacePersistedContactNames(secondScope, [{
      contactIdentityId: secondContact,
      contactIdentityRef: secondContactRef,
      localName: "Otra cuenta",
    }]);

    await replacePersistedContactNames(firstScope, [{
      contactIdentityId: firstContact,
      contactIdentityRef: firstContactRef,
      localName: "Nombre actualizado",
    }]);

    expect(await persistedContactNames(firstScope)).toEqual([{
      scopeKey: firstScope,
      contactIdentityId: firstContact,
      contactIdentityRef: firstContactRef,
      localName: "Nombre actualizado",
    }]);
    expect(await persistedContactNames(secondScope)).toEqual([{
      scopeKey: secondScope,
      contactIdentityId: secondContact,
      contactIdentityRef: secondContactRef,
      localName: "Otra cuenta",
    }]);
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

  it("persists and reloads a complete text message without duplicating its operation", async () => {
    await putPersistedConversation({
      scopeKey: "account-1:device-1",
      conversationId: "direct:v1:conversation",
      canonicalConversationId: "direct:v1:conversation",
      kind: "DIRECT",
      title: "Conversación",
      localIdentityId: "identity-1",
      peerIdentityId: "identity-2",
      peerDeviceId: "device-2",
      lastActivityAt: 789,
    });
    const message = {
      scopeKey: "account-1:device-1",
      messageId: "message-1",
      operationId: "operation-1",
      conversationId: "direct:v1:conversation",
      senderIdentityId: "identity-1",
      senderDeviceId: "device-1",
      recipientIdentityId: "identity-2",
      recipientDeviceId: "device-2",
      messageType: "TEXT" as const,
      encryptedPayload: "SG9sYQ",
      text: "Hola",
      clientCreatedAt: 789,
      senderSequence: 789,
      deliveryState: "DELIVERED" as const,
      isMine: true,
    };

    await expect(savePersistedMessage(message)).resolves.toBe("new");
    await expect(savePersistedMessage(message)).resolves.toBe("duplicate");
    await expect(persistedMessages("account-1:device-1", "direct:v1:conversation"))
      .resolves.toEqual([message]);
  });

  it("isolates persisted messages between accounts and devices", async () => {
    const base = {
      messageId: "message-separated",
      operationId: "operation-separated",
      conversationId: "direct:v1:conversation",
      senderIdentityId: "identity-1",
      messageType: "TEXT" as const,
      encryptedPayload: "SG9sYQ",
      text: "Privado",
      clientCreatedAt: 800,
      deliveryState: "DELIVERED" as const,
      isMine: false,
    };

    await savePersistedMessage({ ...base, scopeKey: "account-1:device-1" });
    await savePersistedMessage({ ...base, scopeKey: "account-1:device-2" });
    await savePersistedMessage({ ...base, scopeKey: "account-2:device-1" });

    expect(await persistedMessages("account-1:device-1")).toHaveLength(1);
    expect(await persistedMessages("account-1:device-2")).toHaveLength(1);
    expect(await persistedMessages("account-2:device-1")).toHaveLength(1);
  });

  it("stages plaintext blocks and atomically publishes only a complete snapshot", async () => {
    const transfer = {
      scopeKey: "identity-web:device-web",
      transferId: "transfer-1",
      snapshotId: "snapshot-1",
      snapshotCutoffCursor: "42",
      totalBlocks: 2,
      snapshotHash: "a".repeat(64),
      status: "RECEIVING" as const,
    };
    await beginHistoryTransfer(transfer);
    await expect(persistHistoryBlock({
      scopeKey: transfer.scopeKey,
      transferId: transfer.transferId,
      blockIndex: 0,
      blockId: "snapshot-1:0",
      operationId: "snapshot-1:0",
      blockHash: "b".repeat(64),
      payload: "first",
    })).resolves.toBe("new");
    const blockDatabase = await openRealtimeDatabase();
    const storedBlock = await new Promise<Record<string, unknown>>((resolve, reject) => {
      const request = blockDatabase.transaction("history-transfer-blocks")
        .objectStore("history-transfer-blocks")
        .get([transfer.scopeKey, transfer.transferId, 0]);
      request.onsuccess = () => resolve(request.result as Record<string, unknown>);
      request.onerror = () => reject(request.error);
    });
    blockDatabase.close();
    expect(storedBlock.payload).toBe("first");
    expect(storedBlock.payloadCiphertext).toBeUndefined();
    await expect(persistedMessages(transfer.scopeKey)).resolves.toEqual([]);
    await expect(finalizeHistoryTransfer(transfer, [], [])).rejects.toThrow();
    await expect(historyTransfer(transfer.scopeKey, transfer.transferId))
      .resolves.toMatchObject({ status: "RECEIVING" });

    await persistHistoryBlock({
      scopeKey: transfer.scopeKey,
      transferId: transfer.transferId,
      blockIndex: 1,
      blockId: "snapshot-1:1",
      operationId: "snapshot-1:1",
      blockHash: "c".repeat(64),
      payload: "second",
    });

    await expect(persistedHistoryBlocks(transfer.scopeKey, transfer.transferId))
      .resolves.toHaveLength(2);
    await finalizeHistoryTransfer(transfer, [{
      scopeKey: transfer.scopeKey,
      conversationId: "direct:v1:conversation",
      canonicalConversationId: "direct:v1:conversation",
      kind: "DIRECT",
      title: "Contacto",
      localIdentityId: "identity-web",
      peerIdentityId: "identity-peer",
      lastActivityAt: 100,
    }], [{
      scopeKey: transfer.scopeKey,
      messageId: "snapshot-message",
      operationId: "snapshot-operation",
      conversationId: "direct:v1:conversation",
      senderIdentityId: "identity-peer",
      senderDeviceId: "android-peer",
      messageType: "TEXT",
      encryptedPayload: "SG9sYQ",
      text: "Hola",
      clientCreatedAt: 100,
      deliveryState: "DELIVERED",
      isMine: false,
    }]);

    await expect(historyTransfer(transfer.scopeKey, transfer.transferId))
      .resolves.toMatchObject({ status: "COMPLETE" });
    await expect(hasCompletedHistoryTransfer(transfer.scopeKey)).resolves.toBe(true);
    await expect(hasCompletedHistoryTransfer("another-web-device")).resolves.toBe(false);
    await expect(persistedMessages(transfer.scopeKey))
      .resolves.toEqual([expect.objectContaining({ text: "Hola" })]);
    await expect(persistedHistoryBlocks(transfer.scopeKey, transfer.transferId))
      .resolves.toEqual([]);
  });

  it("removes staged blocks for abandoned expired transfers", async () => {
    const transfer = {
      scopeKey: "identity:device",
      transferId: "expired-transfer",
      snapshotId: "expired-snapshot",
      snapshotCutoffCursor: "4",
      totalBlocks: 1,
      snapshotHash: "a".repeat(64),
      status: "RECEIVING" as const,
      expiresAt: 10,
    };
    await beginHistoryTransfer(transfer);
    await persistHistoryBlock({
      scopeKey: transfer.scopeKey,
      transferId: transfer.transferId,
      blockIndex: 0,
      blockId: `${transfer.snapshotId}:0`,
      operationId: `${transfer.snapshotId}:0`,
      blockHash: "b".repeat(64),
      payload: "YQ",
    });

    await cleanupExpiredHistoryTransfers(transfer.scopeKey, 11);

    await expect(historyTransfer(transfer.scopeKey, transfer.transferId))
      .resolves.toBeUndefined();
    await expect(persistedHistoryBlocks(transfer.scopeKey, transfer.transferId))
      .resolves.toEqual([]);
  });

  it("stores message content as plaintext in IndexedDB for the temporary unencrypted mode", async () => {
    const message = {
      scopeKey: "identity-web:device-web",
      messageId: "plaintext-message",
      operationId: "plaintext-operation",
      conversationId: "direct:v1:conversation",
      senderIdentityId: "identity-peer",
      messageType: "TEXT" as const,
      encryptedPayload: "c2VjcmV0",
      text: "secreto",
      clientCreatedAt: 101,
      deliveryState: "DELIVERED" as const,
      isMine: false,
    };
    await savePersistedMessage(message);
    const database = await openRealtimeDatabase();
    const stored = await new Promise<Record<string, unknown>>((resolve, reject) => {
      const request = database.transaction("messages").objectStore("messages")
        .get([message.scopeKey, message.messageId]);
      request.onsuccess = () => resolve(request.result as Record<string, unknown>);
      request.onerror = () => reject(request.error);
    });
    database.close();
    expect(stored.text).toBe("secreto");
    expect(stored.encryptedPayload).toBe("c2VjcmV0");
    expect(stored.contentCiphertext).toBeUndefined();
    await expect(persistedMessages(message.scopeKey)).resolves.toEqual([message]);
  });
});
