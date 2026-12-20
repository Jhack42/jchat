export type PersistedInboundOperation = {
  operationId: string;
  messageId: string;
  conversationId?: string;
  senderIdentityId: string;
  senderDeviceId: string;
  encryptedPayload: string;
  clientCreatedAt?: number;
  status: "RECEIVED" | "APPLIED";
};

export type PendingWebOperation = {
  operationId: string;
  messageId: string;
  conversationId: string;
  recipientIdentityId: string;
  recipientDeviceId: string;
  encryptedPayload: string;
  clientCreatedAt: number;
  senderSequence: number;
};

const DATABASE_NAME = "jchat-web-realtime";
const DATABASE_VERSION = 4;
const DEVICE_KEY_STORE = "device-keys";
const INBOUND_OPERATION_STORE = "inbound-operations";
const OUTBOUND_OPERATION_STORE = "outbound-operations";
const CONVERSATION_STORE = "conversations";
const MESSAGE_STORE = "messages";
const HISTORY_TRANSFER_STORE = "history-transfers";
const HISTORY_BLOCK_STORE = "history-transfer-blocks";

export type PersistedWebConversation = {
  scopeKey: string;
  conversationId: string;
  canonicalConversationId: string;
  kind: "DIRECT" | "GROUP";
  title: string;
  localIdentityId: string;
  peerIdentityId?: string;
  peerDeviceId?: string;
  serverOrigin?: string;
  members?: string[];
  lastActivityAt: number;
};

export type PersistedWebMessage = {
  scopeKey: string;
  messageId: string;
  operationId: string;
  conversationId: string;
  senderIdentityId: string;
  senderDeviceId?: string;
  recipientIdentityId?: string;
  recipientDeviceId?: string;
  messageType: "TEXT";
  encryptedPayload: string;
  text: string;
  clientCreatedAt: number;
  createdAt?: number;
  senderSequence?: number;
  acceptedAt?: number;
  deliveredAt?: number;
  serverSequence?: number;
  encryptionMode?: string;
  deletedForEveryone?: boolean;
  deliveryState: "PENDING" | "QUEUED" | "SENT" | "DELIVERED" | "FAILED";
  readAt?: number;
  isMine: boolean;
};

type StoredWebMessage = Omit<PersistedWebMessage, "text" | "encryptedPayload"> & {
  contentIv: string;
  contentCiphertext: string;
};

export type PersistedHistoryTransfer = {
  scopeKey: string;
  transferId: string;
  snapshotId: string;
  snapshotCutoffCursor: string;
  totalBlocks: number;
  snapshotHash: string;
  status: "RECEIVING" | "COMPLETE";
  expiresAt?: number;
  senderIdentityId?: string;
  senderDeviceId?: string;
  recipientIdentityId?: string;
  recipientDeviceId?: string;
};

export type PersistedHistoryBlock = {
  scopeKey: string;
  transferId: string;
  blockIndex: number;
  blockId: string;
  operationId: string;
  blockHash: string;
  payload: string;
};

type StoredHistoryBlock = Omit<PersistedHistoryBlock, "payload"> & {
  payloadIv: string;
  payloadCiphertext: string;
};

const HISTORY_KEY_NAME = "history-aes-gcm-v1";

function base64Url(bytes: Uint8Array): string {
  let binary = "";
  for (const byte of bytes) binary += String.fromCharCode(byte);
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
}

function fromBase64Url(value: string): Uint8Array {
  const encoded = value.replace(/-/g, "+").replace(/_/g, "/");
  const binary = atob(encoded);
  return Uint8Array.from(binary, (character) => character.charCodeAt(0));
}

function arrayBuffer(bytes: Uint8Array): ArrayBuffer {
  const copy = new Uint8Array(bytes.length);
  copy.set(bytes);
  return copy.buffer;
}

async function historyEncryptionKey(): Promise<CryptoKey> {
  const generated = await crypto.subtle.generateKey(
    { name: "AES-GCM", length: 256 },
    false,
    ["encrypt", "decrypt"],
  );
  const database = await openRealtimeDatabase();
  return new Promise((resolve, reject) => {
    const transaction = database.transaction(DEVICE_KEY_STORE, "readwrite");
    const store = transaction.objectStore(DEVICE_KEY_STORE);
    let key: CryptoKey = generated;
    const request = store.get(HISTORY_KEY_NAME);
    request.onsuccess = () => {
      if (request.result) key = request.result as CryptoKey;
      else store.add(generated, HISTORY_KEY_NAME);
    };
    transaction.oncomplete = () => {
      database.close();
      resolve(key);
    };
    transaction.onerror = () => {
      database.close();
      reject(transaction.error ?? new Error("No se pudo proteger el historial local."));
    };
  });
}

async function encryptHistoryContent(
  key: CryptoKey,
  aad: string,
  value: string,
): Promise<{ iv: string; ciphertext: string }> {
  const iv = crypto.getRandomValues(new Uint8Array(12));
  const ciphertext = await crypto.subtle.encrypt(
    {
      name: "AES-GCM",
      iv: arrayBuffer(iv),
      additionalData: arrayBuffer(new TextEncoder().encode(aad)),
    },
    key,
    arrayBuffer(new TextEncoder().encode(value)),
  );
  return { iv: base64Url(iv), ciphertext: base64Url(new Uint8Array(ciphertext)) };
}

async function decryptHistoryContent(
  key: CryptoKey,
  aad: string,
  iv: string,
  ciphertext: string,
): Promise<string> {
  const plaintext = await crypto.subtle.decrypt(
    {
      name: "AES-GCM",
      iv: arrayBuffer(fromBase64Url(iv)),
      additionalData: arrayBuffer(new TextEncoder().encode(aad)),
    },
    key,
    arrayBuffer(fromBase64Url(ciphertext)),
  );
  return new TextDecoder().decode(plaintext);
}

export async function openRealtimeDatabase(): Promise<IDBDatabase> {
  return new Promise((resolve, reject) => {
    const request = indexedDB.open(DATABASE_NAME, DATABASE_VERSION);
    request.onupgradeneeded = () => {
      const database = request.result;
      if (!database.objectStoreNames.contains(DEVICE_KEY_STORE)) {
        database.createObjectStore(DEVICE_KEY_STORE);
      }
      if (!database.objectStoreNames.contains(INBOUND_OPERATION_STORE)) {
        database.createObjectStore(INBOUND_OPERATION_STORE, { keyPath: "operationId" });
      }
      if (!database.objectStoreNames.contains(OUTBOUND_OPERATION_STORE)) {
        database.createObjectStore(OUTBOUND_OPERATION_STORE, { keyPath: "operationId" });
      }
      if (!database.objectStoreNames.contains(CONVERSATION_STORE)) {
        const conversations = database.createObjectStore(CONVERSATION_STORE, {
          keyPath: ["scopeKey", "conversationId"],
        });
        conversations.createIndex("scopeKey", "scopeKey");
      }
      if (!database.objectStoreNames.contains(MESSAGE_STORE)) {
        const messages = database.createObjectStore(MESSAGE_STORE, {
          keyPath: ["scopeKey", "messageId"],
        });
        messages.createIndex("scopeOperation", ["scopeKey", "operationId"], { unique: true });
        messages.createIndex("conversation", ["scopeKey", "conversationId"]);
      }
      if (!database.objectStoreNames.contains(HISTORY_TRANSFER_STORE)) {
        database.createObjectStore(HISTORY_TRANSFER_STORE, {
          keyPath: ["scopeKey", "transferId"],
        });
      }
      if (!database.objectStoreNames.contains(HISTORY_BLOCK_STORE)) {
        const blocks = database.createObjectStore(HISTORY_BLOCK_STORE, {
          keyPath: ["scopeKey", "transferId", "blockIndex"],
        });
        blocks.createIndex("transfer", ["scopeKey", "transferId"]);
      }
    };
    request.onsuccess = () => {
      request.result.onversionchange = () => request.result.close();
      resolve(request.result);
    };
    request.onerror = () => reject(request.error ?? new Error("No se pudo abrir IndexedDB."));
    request.onblocked = () => reject(new Error("La actualización de IndexedDB está bloqueada."));
  });
}

export async function saveInboundOperation(
  operation: Omit<PersistedInboundOperation, "status">,
): Promise<"new" | "pending" | "applied"> {
  const database = await openRealtimeDatabase();
  return new Promise((resolve, reject) => {
    const transaction = database.transaction(INBOUND_OPERATION_STORE, "readwrite");
    const store = transaction.objectStore(INBOUND_OPERATION_STORE);
    let result: "new" | "pending" | "applied" | null = null;
    const request = store.get(operation.operationId);
    request.onsuccess = () => {
      const existing = request.result as PersistedInboundOperation | undefined;
      if (existing) {
        result = existing.status === "APPLIED" ? "applied" : "pending";
        return;
      }
      store.add({ ...operation, status: "RECEIVED" } satisfies PersistedInboundOperation);
      result = "new";
    };
    transaction.oncomplete = () => {
      database.close();
      if (result === null) reject(new Error("No se pudo registrar la operación entrante."));
      else resolve(result);
    };
    transaction.onerror = () => {
      database.close();
      reject(transaction.error ?? new Error("No se pudo registrar la operación entrante."));
    };
    transaction.onabort = () => {
      database.close();
      reject(transaction.error ?? new Error("Se canceló el registro de la operación entrante."));
    };
  });
}

export async function markInboundOperationApplied(operationId: string): Promise<void> {
  const database = await openRealtimeDatabase();
  return new Promise((resolve, reject) => {
    const transaction = database.transaction(INBOUND_OPERATION_STORE, "readwrite");
    const store = transaction.objectStore(INBOUND_OPERATION_STORE);
    const request = store.get(operationId);
    request.onsuccess = () => {
      const operation = request.result as PersistedInboundOperation | undefined;
      if (!operation) {
        transaction.abort();
        return;
      }
      store.put({ ...operation, status: "APPLIED" });
    };
    transaction.oncomplete = () => {
      database.close();
      resolve();
    };
    transaction.onerror = () => {
      database.close();
      reject(transaction.error ?? new Error("No se pudo confirmar la operación entrante."));
    };
    transaction.onabort = () => {
      database.close();
      reject(transaction.error ?? new Error("No se pudo confirmar la operación entrante."));
    };
  });
}

export async function pendingInboundOperations(): Promise<PersistedInboundOperation[]> {
  const database = await openRealtimeDatabase();
  return new Promise((resolve, reject) => {
    const transaction = database.transaction(INBOUND_OPERATION_STORE, "readonly");
    const request = transaction.objectStore(INBOUND_OPERATION_STORE).getAll();
    request.onsuccess = () => {
      resolve((request.result as PersistedInboundOperation[])
        .filter((operation) => operation.status === "RECEIVED"));
    };
    request.onerror = () => reject(request.error ?? new Error("No se pudieron leer operaciones pendientes."));
    transaction.oncomplete = () => database.close();
    transaction.onerror = () => {
      database.close();
      reject(transaction.error ?? new Error("No se pudieron leer operaciones pendientes."));
    };
  });
}

export async function putPendingWebOperation(operation: PendingWebOperation): Promise<void> {
  const database = await openRealtimeDatabase();
  return new Promise((resolve, reject) => {
    const transaction = database.transaction(OUTBOUND_OPERATION_STORE, "readwrite");
    transaction.objectStore(OUTBOUND_OPERATION_STORE).put(operation);
    transaction.oncomplete = () => {
      database.close();
      resolve();
    };
    transaction.onerror = () => {
      database.close();
      reject(transaction.error ?? new Error("No se pudo persistir la operación saliente."));
    };
  });
}

export async function pendingWebOperations(): Promise<PendingWebOperation[]> {
  const database = await openRealtimeDatabase();
  return new Promise((resolve, reject) => {
    const transaction = database.transaction(OUTBOUND_OPERATION_STORE, "readonly");
    const request = transaction.objectStore(OUTBOUND_OPERATION_STORE).getAll();
    request.onsuccess = () => resolve(request.result as PendingWebOperation[]);
    request.onerror = () => reject(request.error ?? new Error("No se pudieron leer operaciones salientes."));
    transaction.oncomplete = () => database.close();
    transaction.onerror = () => {
      database.close();
      reject(transaction.error ?? new Error("No se pudieron leer operaciones salientes."));
    };
  });
}

export async function removePendingWebOperation(operationId: string): Promise<void> {
  const database = await openRealtimeDatabase();
  return new Promise((resolve, reject) => {
    const transaction = database.transaction(OUTBOUND_OPERATION_STORE, "readwrite");
    transaction.objectStore(OUTBOUND_OPERATION_STORE).delete(operationId);
    transaction.oncomplete = () => {
      database.close();
      resolve();
    };
    transaction.onerror = () => {
      database.close();
      reject(transaction.error ?? new Error("No se pudo retirar la operación saliente."));
    };
  });
}

export async function putPersistedConversation(
  conversation: PersistedWebConversation,
): Promise<void> {
  const database = await openRealtimeDatabase();
  return new Promise((resolve, reject) => {
    const transaction = database.transaction(CONVERSATION_STORE, "readwrite");
    transaction.objectStore(CONVERSATION_STORE).put(conversation);
    transaction.oncomplete = () => {
      database.close();
      resolve();
    };
    transaction.onerror = () => {
      database.close();
      reject(transaction.error ?? new Error("No se pudo persistir la conversación."));
    };
  });
}

export async function persistedConversations(scopeKey: string): Promise<PersistedWebConversation[]> {
  const database = await openRealtimeDatabase();
  return new Promise((resolve, reject) => {
    const transaction = database.transaction(CONVERSATION_STORE, "readonly");
    const request = transaction.objectStore(CONVERSATION_STORE)
      .index("scopeKey")
      .getAll(scopeKey);
    request.onsuccess = () => resolve(request.result as PersistedWebConversation[]);
    request.onerror = () => reject(request.error ?? new Error("No se pudieron recuperar las conversaciones."));
    transaction.oncomplete = () => database.close();
  });
}

export async function savePersistedMessage(
  message: PersistedWebMessage,
): Promise<"new" | "duplicate"> {
  const key = await historyEncryptionKey();
  const sealed = await encryptHistoryContent(
    key,
    `${message.scopeKey}\n${message.messageId}\n${message.operationId}`,
    JSON.stringify({ text: message.text, encryptedPayload: message.encryptedPayload }),
  );
  const { text: _text, encryptedPayload: _payload, ...metadata } = message;
  const stored: StoredWebMessage = {
    ...metadata,
    contentIv: sealed.iv,
    contentCiphertext: sealed.ciphertext,
  };
  const database = await openRealtimeDatabase();
  return new Promise((resolve, reject) => {
    const transaction = database.transaction(MESSAGE_STORE, "readwrite");
    const store = transaction.objectStore(MESSAGE_STORE);
    const operationRequest = store.index("scopeOperation").get([
      message.scopeKey,
      message.operationId,
    ]);
    let result: "new" | "duplicate" = "new";
    operationRequest.onsuccess = () => {
      if (operationRequest.result) {
        result = "duplicate";
        return;
      }
      store.add(stored);
    };
    transaction.oncomplete = () => {
      database.close();
      resolve(result);
    };
    transaction.onerror = () => {
      database.close();
      reject(transaction.error ?? new Error("No se pudo persistir el mensaje."));
    };
  });
}

export async function persistedMessages(
  scopeKey: string,
  conversationId?: string,
): Promise<PersistedWebMessage[]> {
  const key = await historyEncryptionKey();
  const database = await openRealtimeDatabase();
  const storedMessages = await new Promise<Array<StoredWebMessage | PersistedWebMessage>>((resolve, reject) => {
    const transaction = database.transaction(MESSAGE_STORE, "readonly");
    const store = transaction.objectStore(MESSAGE_STORE);
    const request = conversationId
      ? store.index("conversation").getAll([scopeKey, conversationId])
      : store.index("conversation").getAll();
    request.onsuccess = () => {
      resolve((request.result as Array<StoredWebMessage | PersistedWebMessage>)
        .filter((message) => message.scopeKey === scopeKey));
    };
    request.onerror = () => reject(request.error ?? new Error("No se pudieron recuperar los mensajes."));
    transaction.oncomplete = () => database.close();
  });
  const decrypted: PersistedWebMessage[] = [];
  for (const stored of storedMessages) {
    if ("contentCiphertext" in stored) {
      const content = JSON.parse(await decryptHistoryContent(
        key,
        `${stored.scopeKey}\n${stored.messageId}\n${stored.operationId}`,
        stored.contentIv,
        stored.contentCiphertext,
      )) as { text: string; encryptedPayload: string };
      const { contentIv: _iv, contentCiphertext: _ciphertext, ...metadata } = stored;
      decrypted.push({ ...metadata, ...content });
      continue;
    }

    const sealed = await encryptHistoryContent(
      key,
      `${stored.scopeKey}\n${stored.messageId}\n${stored.operationId}`,
      JSON.stringify({ text: stored.text, encryptedPayload: stored.encryptedPayload }),
    );
    const { text: _text, encryptedPayload: _payload, ...metadata } = stored;
    const migrated: StoredWebMessage = {
      ...metadata,
      contentIv: sealed.iv,
      contentCiphertext: sealed.ciphertext,
    };
    const writeDatabase = await openRealtimeDatabase();
    await new Promise<void>((resolve, reject) => {
      const transaction = writeDatabase.transaction(MESSAGE_STORE, "readwrite");
      const messageStore = transaction.objectStore(MESSAGE_STORE);
      const currentRequest = messageStore.get([stored.scopeKey, stored.messageId]);
      currentRequest.onsuccess = () => {
        const current = currentRequest.result as StoredWebMessage | PersistedWebMessage | undefined;
        if (current && !("contentCiphertext" in current)) messageStore.put(migrated);
      };
      transaction.oncomplete = () => {
        writeDatabase.close();
        resolve();
      };
      transaction.onerror = () => {
        writeDatabase.close();
        reject(transaction.error ?? new Error("No se pudo cifrar el historial Web existente."));
      };
    });
    decrypted.push(stored);
  }
  return decrypted;
}

export async function beginHistoryTransfer(transfer: PersistedHistoryTransfer): Promise<void> {
  const persistedTransfer = {
    ...transfer,
    expiresAt: transfer.expiresAt ?? Date.now() + 15 * 60 * 1000,
  };
  const database = await openRealtimeDatabase();
  return new Promise((resolve, reject) => {
    const transaction = database.transaction(HISTORY_TRANSFER_STORE, "readwrite");
    const store = transaction.objectStore(HISTORY_TRANSFER_STORE);
    const request = store.get([transfer.scopeKey, transfer.transferId]);
    request.onsuccess = () => {
      const current = request.result as PersistedHistoryTransfer | undefined;
      if (current && (
        current.snapshotId !== transfer.snapshotId
        || current.totalBlocks !== transfer.totalBlocks
        || current.snapshotHash !== transfer.snapshotHash
        || current.snapshotCutoffCursor !== transfer.snapshotCutoffCursor
        || current.senderIdentityId !== transfer.senderIdentityId
        || current.senderDeviceId !== transfer.senderDeviceId
        || current.recipientIdentityId !== transfer.recipientIdentityId
        || current.recipientDeviceId !== transfer.recipientDeviceId
      )) {
        transaction.abort();
        return;
      }
      if (!current) {
        store.add(persistedTransfer);
      } else if (current.status === "COMPLETE") {
        store.put({ ...persistedTransfer, status: "RECEIVING" });
      }
    };
    transaction.oncomplete = () => {
      database.close();
      resolve();
    };
    transaction.onerror = () => {
      database.close();
      reject(transaction.error ?? new Error("No se pudo iniciar la transferencia de historial."));
    };
    transaction.onabort = () => {
      database.close();
      reject(transaction.error ?? new Error("La transferencia de historial no coincide con su estado previo."));
    };
  });
}

export async function cleanupExpiredHistoryTransfers(
  scopeKey: string,
  now = Date.now(),
): Promise<void> {
  const database = await openRealtimeDatabase();
  return new Promise((resolve, reject) => {
    const transaction = database.transaction(
      [HISTORY_TRANSFER_STORE, HISTORY_BLOCK_STORE],
      "readwrite",
    );
    const transferStore = transaction.objectStore(HISTORY_TRANSFER_STORE);
    const transferRequest = transferStore.getAll();
    transferRequest.onsuccess = () => {
      const expired = (transferRequest.result as PersistedHistoryTransfer[])
        .filter((transfer) => transfer.scopeKey === scopeKey
          && transfer.status === "RECEIVING"
          && transfer.expiresAt !== undefined
          && transfer.expiresAt <= now);
      const blockIndex = transaction.objectStore(HISTORY_BLOCK_STORE).index("transfer");
      for (const transfer of expired) {
        transferStore.delete([transfer.scopeKey, transfer.transferId]);
        const blockRequest = blockIndex.openCursor(
          IDBKeyRange.only([transfer.scopeKey, transfer.transferId]),
        );
        blockRequest.onsuccess = () => {
          const cursor = blockRequest.result;
          if (!cursor) return;
          cursor.delete();
          cursor.continue();
        };
      }
    };
    transaction.oncomplete = () => {
      database.close();
      resolve();
    };
    transaction.onerror = () => {
      database.close();
      reject(transaction.error ?? new Error("No se pudieron limpiar transferencias expiradas."));
    };
  });
}

export async function discardHistoryTransfer(
  scopeKey: string,
  transferId: string,
): Promise<void> {
  const database = await openRealtimeDatabase();
  return new Promise((resolve, reject) => {
    const transaction = database.transaction(
      [HISTORY_TRANSFER_STORE, HISTORY_BLOCK_STORE],
      "readwrite",
    );
    transaction.objectStore(HISTORY_TRANSFER_STORE).delete([scopeKey, transferId]);
    const blockRequest = transaction.objectStore(HISTORY_BLOCK_STORE)
      .index("transfer")
      .openCursor(IDBKeyRange.only([scopeKey, transferId]));
    blockRequest.onsuccess = () => {
      const cursor = blockRequest.result;
      if (!cursor) return;
      cursor.delete();
      cursor.continue();
    };
    transaction.oncomplete = () => {
      database.close();
      resolve();
    };
    transaction.onerror = () => {
      database.close();
      reject(transaction.error ?? new Error("No se pudo descartar la transferencia."));
    };
  });
}

export async function historyTransfer(
  scopeKey: string,
  transferId: string,
): Promise<PersistedHistoryTransfer | undefined> {
  const database = await openRealtimeDatabase();
  return new Promise((resolve, reject) => {
    const transaction = database.transaction(HISTORY_TRANSFER_STORE, "readonly");
    const request = transaction.objectStore(HISTORY_TRANSFER_STORE)
      .get([scopeKey, transferId]);
    request.onsuccess = () => resolve(request.result as PersistedHistoryTransfer | undefined);
    request.onerror = () => reject(request.error ?? new Error("No se pudo recuperar el estado de transferencia."));
    transaction.oncomplete = () => database.close();
  });
}

export async function activeHistoryTransfers(scopeKey: string): Promise<PersistedHistoryTransfer[]> {
  await cleanupExpiredHistoryTransfers(scopeKey);
  const database = await openRealtimeDatabase();
  return new Promise((resolve, reject) => {
    const transaction = database.transaction(HISTORY_TRANSFER_STORE, "readonly");
    const request = transaction.objectStore(HISTORY_TRANSFER_STORE).getAll();
    request.onsuccess = () => resolve((request.result as PersistedHistoryTransfer[])
      .filter((transfer) => transfer.scopeKey === scopeKey && transfer.status === "RECEIVING"));
    request.onerror = () => reject(request.error ?? new Error("No se pudieron recuperar transferencias pendientes."));
    transaction.oncomplete = () => database.close();
  });
}

export async function persistHistoryBlock(
  block: PersistedHistoryBlock,
): Promise<"new" | "duplicate"> {
  const key = await historyEncryptionKey();
  const sealed = await encryptHistoryContent(
    key,
    `${block.scopeKey}\n${block.transferId}\n${block.blockIndex}`,
    block.payload,
  );
  const { payload: _payload, ...metadata } = block;
  const stored: StoredHistoryBlock = {
    ...metadata,
    payloadIv: sealed.iv,
    payloadCiphertext: sealed.ciphertext,
  };
  const database = await openRealtimeDatabase();
  return new Promise((resolve, reject) => {
    const transaction = database.transaction(HISTORY_BLOCK_STORE, "readwrite");
    const store = transaction.objectStore(HISTORY_BLOCK_STORE);
    let result: "new" | "duplicate" | null = null;
    const request = store.get([block.scopeKey, block.transferId, block.blockIndex]);
    request.onsuccess = () => {
      const existing = request.result as PersistedHistoryBlock | undefined;
      if (existing) {
        if (existing.blockHash !== block.blockHash || existing.blockId !== block.blockId) {
          transaction.abort();
          return;
        }
        result = "duplicate";
        return;
      }
      store.add(stored);
      result = "new";
    };
    transaction.oncomplete = () => {
      database.close();
      if (result === null) reject(new Error("No se pudo confirmar la escritura del bloque."));
      else resolve(result);
    };
    transaction.onerror = () => {
      database.close();
      reject(transaction.error ?? new Error("No se pudo persistir el bloque de historial."));
    };
    transaction.onabort = () => {
      database.close();
      reject(transaction.error ?? new Error("El bloque duplicado no coincide con el contenido guardado."));
    };
  });
}

export async function persistedHistoryBlocks(
  scopeKey: string,
  transferId: string,
): Promise<PersistedHistoryBlock[]> {
  const key = await historyEncryptionKey();
  const database = await openRealtimeDatabase();
  const blocks = await new Promise<StoredHistoryBlock[]>((resolve, reject) => {
    const transaction = database.transaction(HISTORY_BLOCK_STORE, "readonly");
    const request = transaction.objectStore(HISTORY_BLOCK_STORE)
      .index("transfer")
      .getAll([scopeKey, transferId]);
    request.onsuccess = () => resolve(request.result as StoredHistoryBlock[]);
    request.onerror = () => reject(request.error ?? new Error("No se pudieron recuperar los bloques."));
    transaction.oncomplete = () => database.close();
  });
  const result: PersistedHistoryBlock[] = [];
  for (const block of blocks) {
    const payload = await decryptHistoryContent(
      key,
      `${block.scopeKey}\n${block.transferId}\n${block.blockIndex}`,
      block.payloadIv,
      block.payloadCiphertext,
    );
    const { payloadIv: _iv, payloadCiphertext: _ciphertext, ...metadata } = block;
    result.push({ ...metadata, payload });
  }
  return result;
}

export async function finalizeHistoryTransfer(
  transfer: PersistedHistoryTransfer,
  conversations: PersistedWebConversation[],
  messages: PersistedWebMessage[],
): Promise<void> {
  const [currentTransfer, stagedBlocks] = await Promise.all([
    historyTransfer(transfer.scopeKey, transfer.transferId),
    persistedHistoryBlocks(transfer.scopeKey, transfer.transferId),
  ]);
  if (!currentTransfer
    || currentTransfer.status !== "RECEIVING"
    || currentTransfer.snapshotHash !== transfer.snapshotHash
    || stagedBlocks.length !== transfer.totalBlocks
    || new Set(stagedBlocks.map((block) => block.blockIndex)).size !== transfer.totalBlocks) {
    throw new Error("El snapshot no está completo para su finalización.");
  }
  const key = await historyEncryptionKey();
  const encryptedMessages = await Promise.all(messages.map(async (message) => {
    const sealed = await encryptHistoryContent(
      key,
      `${message.scopeKey}\n${message.messageId}\n${message.operationId}`,
      JSON.stringify({ text: message.text, encryptedPayload: message.encryptedPayload }),
    );
    const { text: _text, encryptedPayload: _payload, ...metadata } = message;
    return {
      ...metadata,
      contentIv: sealed.iv,
      contentCiphertext: sealed.ciphertext,
    } satisfies StoredWebMessage;
  }));
  const database = await openRealtimeDatabase();
  return new Promise((resolve, reject) => {
    const transaction = database.transaction(
      [CONVERSATION_STORE, MESSAGE_STORE, HISTORY_TRANSFER_STORE, HISTORY_BLOCK_STORE],
      "readwrite",
    );
    const transferStore = transaction.objectStore(HISTORY_TRANSFER_STORE);
    const transferRequest = transferStore.get([transfer.scopeKey, transfer.transferId]);
    let messageIndex = 0;
    transferRequest.onsuccess = () => {
      const current = transferRequest.result as PersistedHistoryTransfer | undefined;
      if (!current || current.snapshotHash !== transfer.snapshotHash
        || current.status !== "RECEIVING") {
        transaction.abort();
        return;
      }
      const blocksRequest = transaction.objectStore(HISTORY_BLOCK_STORE)
        .index("transfer")
        .getAll([transfer.scopeKey, transfer.transferId]);
      blocksRequest.onsuccess = () => {
        const blocks = blocksRequest.result as StoredHistoryBlock[];
        const indices = new Set(blocks.map((block) => block.blockIndex));
        if (blocks.length !== transfer.totalBlocks
          || indices.size !== transfer.totalBlocks
          || Array.from({ length: transfer.totalBlocks }, (_, index) => index)
            .some((index) => !indices.has(index))) {
          transaction.abort();
          return;
        }
        const conversationStore = transaction.objectStore(CONVERSATION_STORE);
        conversations.forEach((conversation) => conversationStore.put(conversation));
        const messageStore = transaction.objectStore(MESSAGE_STORE);
        const addNextMessage = () => {
          if (messageIndex >= encryptedMessages.length) {
            transferStore.put({ ...current, status: "COMPLETE" });
            const blockStore = transaction.objectStore(HISTORY_BLOCK_STORE);
            const blockRequest = blockStore.index("transfer").openCursor(
              IDBKeyRange.only([transfer.scopeKey, transfer.transferId]),
            );
            blockRequest.onsuccess = () => {
              const cursor = blockRequest.result;
              if (!cursor) return;
              cursor.delete();
              cursor.continue();
            };
            return;
          }
          const message = encryptedMessages[messageIndex++];
          const existing = messageStore.index("scopeOperation").get([
            message.scopeKey,
            message.operationId,
          ]);
          existing.onsuccess = () => {
            if (!existing.result) messageStore.put(message);
            addNextMessage();
          };
        };
        addNextMessage();
      };
    };
    transaction.oncomplete = () => {
      database.close();
      resolve();
    };
    transaction.onerror = () => {
      database.close();
      reject(transaction.error ?? new Error("No se pudo finalizar el snapshot de historial."));
    };
    transaction.onabort = () => {
      database.close();
      reject(new Error("Se canceló la finalización del snapshot."));
    };
  });
}
