export function encodeBase64Url(bytes: Uint8Array): string {
  let binary = "";
  for (const byte of bytes) binary += String.fromCharCode(byte);
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
}

export function decodeBase64Url(value: string): Uint8Array {
  const binary = atob(value.replace(/-/g, "+").replace(/_/g, "/"));
  return Uint8Array.from(binary, (character) => character.charCodeAt(0));
}

function arrayBuffer(bytes: Uint8Array): ArrayBuffer {
  const copy = new Uint8Array(bytes.length);
  copy.set(bytes);
  return copy.buffer;
}

export async function sha256Hex(bytes: Uint8Array): Promise<string> {
  const digest = new Uint8Array(await crypto.subtle.digest("SHA-256", arrayBuffer(bytes)));
  return Array.from(digest, (byte) => byte.toString(16).padStart(2, "0")).join("");
}

export function requestSigningBytes(
  transferId: string,
  senderIdentityId: string,
  senderDeviceId: string,
  recipientIdentityId: string,
  recipientDeviceId: string,
): Uint8Array {
  return new TextEncoder().encode([
    "JCHAT_HISTORY_TRANSFER_REQUEST_V1",
    `transfer_id=${transferId}`,
    `sender_identity_id=${senderIdentityId}`,
    `sender_device_id=${senderDeviceId}`,
    `recipient_identity_id=${recipientIdentityId}`,
    `recipient_device_id=${recipientDeviceId}`,
  ].join("\n"));
}

export function startSigningBytes(offer: {
  transferId: string;
  snapshotId: string;
  snapshotCutoffCursor: string;
  totalBlocks: number;
  snapshotHash: string;
  senderIdentityId: string;
  senderDeviceId: string;
  recipientIdentityId: string;
  recipientDeviceId: string;
}): Uint8Array {
  return new TextEncoder().encode([
    "JCHAT_HISTORY_TRANSFER_START_V1",
    `transfer_id=${offer.transferId}`,
    `snapshot_id=${offer.snapshotId}`,
    `snapshot_cutoff_cursor=${offer.snapshotCutoffCursor}`,
    `total_blocks=${offer.totalBlocks}`,
    `snapshot_hash=${offer.snapshotHash}`,
    `sender_identity_id=${offer.senderIdentityId}`,
    `sender_device_id=${offer.senderDeviceId}`,
    `recipient_identity_id=${offer.recipientIdentityId}`,
    `recipient_device_id=${offer.recipientDeviceId}`,
  ].join("\n"));
}

export function blockSigningBytes(block: {
  transferId: string;
  snapshotId: string;
  blockId: string;
  blockIndex: number;
  totalBlocks: number;
  blockHash: string;
}): Uint8Array {
  return new TextEncoder().encode([
    "JCHAT_HISTORY_TRANSFER_BLOCK_V1",
    `transfer_id=${block.transferId}`,
    `snapshot_id=${block.snapshotId}`,
    `block_id=${block.blockId}`,
    `block_index=${block.blockIndex}`,
    `total_blocks=${block.totalBlocks}`,
    `block_hash=${block.blockHash}`,
  ].join("\n"));
}

export function ackSigningBytes(ack: {
  transferId: string;
  snapshotId: string;
  blockId: string;
  blockIndex: number;
  blockHash: string;
  recipientIdentityId: string;
  recipientDeviceId: string;
}): Uint8Array {
  return new TextEncoder().encode([
    "JCHAT_HISTORY_TRANSFER_ACK_V1",
    `transfer_id=${ack.transferId}`,
    `snapshot_id=${ack.snapshotId}`,
    `block_id=${ack.blockId}`,
    `block_index=${ack.blockIndex}`,
    `block_hash=${ack.blockHash}`,
    `recipient_identity_id=${ack.recipientIdentityId}`,
    `recipient_device_id=${ack.recipientDeviceId}`,
  ].join("\n"));
}

export function resumeSigningBytes(resume: {
  transferId: string;
  snapshotId: string;
  receivedBlocks: number[];
  recipientIdentityId: string;
  recipientDeviceId: string;
}): Uint8Array {
  return new TextEncoder().encode([
    "JCHAT_HISTORY_TRANSFER_RESUME_V1",
    `transfer_id=${resume.transferId}`,
    `snapshot_id=${resume.snapshotId}`,
    `received_blocks=${resume.receivedBlocks.join(",")}`,
    `recipient_identity_id=${resume.recipientIdentityId}`,
    `recipient_device_id=${resume.recipientDeviceId}`,
  ].join("\n"));
}

export function completeSigningBytes(complete: {
  transferId: string;
  snapshotId: string;
  snapshotHash: string;
  recipientIdentityId: string;
  recipientDeviceId: string;
}): Uint8Array {
  return new TextEncoder().encode([
    "JCHAT_HISTORY_TRANSFER_COMPLETE_V1",
    `transfer_id=${complete.transferId}`,
    `snapshot_id=${complete.snapshotId}`,
    `snapshot_hash=${complete.snapshotHash}`,
    `recipient_identity_id=${complete.recipientIdentityId}`,
    `recipient_device_id=${complete.recipientDeviceId}`,
  ].join("\n"));
}

export function cancelSigningBytes(cancel: {
  transferId: string;
  reason: string;
  senderIdentityId: string;
  senderDeviceId: string;
  recipientIdentityId: string;
  recipientDeviceId: string;
}): Uint8Array {
  return new TextEncoder().encode([
    "JCHAT_HISTORY_TRANSFER_CANCEL_V1",
    `transfer_id=${cancel.transferId}`,
    `reason=${cancel.reason}`,
    `sender_identity_id=${cancel.senderIdentityId}`,
    `sender_device_id=${cancel.senderDeviceId}`,
    `recipient_identity_id=${cancel.recipientIdentityId}`,
    `recipient_device_id=${cancel.recipientDeviceId}`,
  ].join("\n"));
}

export async function signDeviceOperation(
  keyPair: CryptoKeyPair,
  canonicalBytes: Uint8Array,
): Promise<string> {
  return encodeBase64Url(new Uint8Array(await crypto.subtle.sign(
    { name: "Ed25519" },
    keyPair.privateKey,
    arrayBuffer(canonicalBytes),
  )));
}

export async function verifyDeviceOperation(
  publicKey: string,
  canonicalBytes: Uint8Array,
  signature: string,
): Promise<boolean> {
  const imported = await crypto.subtle.importKey(
    "raw",
    arrayBuffer(decodeBase64Url(publicKey)),
    { name: "Ed25519" },
    false,
    ["verify"],
  );
  return crypto.subtle.verify(
    { name: "Ed25519" },
    imported,
    arrayBuffer(decodeBase64Url(signature)),
    arrayBuffer(canonicalBytes),
  );
}
