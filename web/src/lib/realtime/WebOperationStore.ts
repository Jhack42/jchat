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
const DATABASE_VERSION = 2;
const DEVICE_KEY_STORE = "device-keys";
const INBOUND_OPERATION_STORE = "inbound-operations";
const OUTBOUND_OPERATION_STORE = "outbound-operations";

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
