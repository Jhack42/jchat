import { sha256Hex } from "./HistoryTransferProtocol";

export const MAX_PROFILE_AVATAR_BYTES = 512 * 1024;
const PROFILE_IDENTITY_REF_PREFIX = "jchat:identity:v1:ed25519-sha256:";
const PROFILE_HASH_PATTERN = /^[a-f0-9]{64}$/;
const PROFILE_UUID_PATTERN =
  /^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;

export type ProfileAvatarManifest = {
  identity_ref: string;
  avatar_version: number;
  update_id: string;
  previous_manifest_hash: string;
  status: "AVAILABLE" | "REMOVED";
  image_sha256: string;
  image_size_bytes: number;
  mime_type: string;
  updated_at: number;
  signing_device_id: string;
  signing_key_id: string;
};

export type ProfileAvatarPolicy = {
  owner_identity_ref: string;
  policy_version: number;
  previous_policy_hash: string;
  privacy_mode: string;
  recipient_identity_refs: string[];
  signing_device_id: string;
  signing_key_id: string;
};

export function isProfileIdentityRef(value: string): boolean {
  const fingerprint = value.startsWith(PROFILE_IDENTITY_REF_PREFIX)
    ? value.slice(PROFILE_IDENTITY_REF_PREFIX.length)
    : "";
  return fingerprint.length === 43 && /^[A-Za-z0-9_-]+$/.test(fingerprint);
}

export function isValidProfileAvatarManifest(
  manifest: ProfileAvatarManifest,
): boolean {
  if (
    !isProfileIdentityRef(manifest.identity_ref)
    || !Number.isSafeInteger(manifest.avatar_version)
    || manifest.avatar_version < 1
    || !PROFILE_UUID_PATTERN.test(manifest.update_id)
    || !/^[a-f0-9]{0,64}$/.test(manifest.previous_manifest_hash)
    || !PROFILE_UUID_PATTERN.test(manifest.signing_device_id)
    || !manifest.signing_key_id.startsWith("dk1:")
    || !Number.isSafeInteger(manifest.updated_at)
    || manifest.updated_at < 1
  ) {
    return false;
  }
  if (manifest.status === "AVAILABLE") {
    return manifest.image_size_bytes >= 1
      && manifest.image_size_bytes <= MAX_PROFILE_AVATAR_BYTES
      && PROFILE_HASH_PATTERN.test(manifest.image_sha256)
      && manifest.mime_type === "image/jpeg";
  }
  return manifest.status === "REMOVED"
    && manifest.image_size_bytes === 0
    && manifest.image_sha256 === ""
    && manifest.mime_type === "";
}

export function isValidProfileAvatarPolicy(
  policy: ProfileAvatarPolicy,
): boolean {
  return isProfileIdentityRef(policy.owner_identity_ref)
    && Number.isSafeInteger(policy.policy_version)
    && policy.policy_version > 0
    && /^[a-f0-9]{0,64}$/.test(policy.previous_policy_hash)
    && policy.privacy_mode === "TLS_ONLY"
    && PROFILE_UUID_PATTERN.test(policy.signing_device_id)
    && policy.signing_key_id.startsWith("dk1:")
    && policy.recipient_identity_refs.length <= 1_000
    && policy.recipient_identity_refs.every(isProfileIdentityRef)
    && policy.recipient_identity_refs.every((identityRef, index, list) =>
      index === 0 || list[index - 1] < identityRef);
}

export function profileAvatarManifestSigningBytes(
  manifest: ProfileAvatarManifest,
): Uint8Array {
  return new TextEncoder().encode([
    "JCHAT_PROFILE_AVATAR_V1",
    manifest.identity_ref,
    String(manifest.avatar_version),
    manifest.update_id,
    manifest.previous_manifest_hash,
    manifest.status,
    manifest.image_sha256,
    String(manifest.image_size_bytes),
    manifest.mime_type,
    String(manifest.updated_at),
    manifest.signing_device_id,
    manifest.signing_key_id,
  ].join("\n"));
}

export function profileAvatarPolicySigningBytes(
  policy: ProfileAvatarPolicy,
): Uint8Array {
  return new TextEncoder().encode([
    "JCHAT_PROFILE_AVATAR_POLICY_V1",
    policy.owner_identity_ref,
    String(policy.policy_version),
    policy.previous_policy_hash,
    policy.privacy_mode,
    policy.signing_device_id,
    policy.signing_key_id,
    ...policy.recipient_identity_refs,
  ].join("\n"));
}

export async function profileAvatarManifestHash(
  manifest: ProfileAvatarManifest,
): Promise<string> {
  return sha256Hex(new TextEncoder().encode([
    "JCHAT_PROFILE_AVATAR_V1",
    manifest.identity_ref,
    String(manifest.avatar_version),
    manifest.update_id,
    manifest.previous_manifest_hash,
    manifest.status,
    manifest.image_sha256,
    String(manifest.image_size_bytes),
    manifest.mime_type,
    String(manifest.updated_at),
  ].join("\n")));
}

export async function profileAvatarPolicyHash(
  policy: ProfileAvatarPolicy,
): Promise<string> {
  return sha256Hex(new TextEncoder().encode([
    "JCHAT_PROFILE_AVATAR_POLICY_V1",
    policy.owner_identity_ref,
    String(policy.policy_version),
    policy.previous_policy_hash,
    policy.privacy_mode,
    ...policy.recipient_identity_refs,
  ].join("\n")));
}

export async function validateProfileAvatarImage(
  manifest: ProfileAvatarManifest,
  image: Uint8Array,
): Promise<boolean> {
  return manifest.status === "AVAILABLE"
    && image.byteLength === manifest.image_size_bytes
    && image.byteLength <= MAX_PROFILE_AVATAR_BYTES
    && image[0] === 0xff
    && image[1] === 0xd8
    && image[2] === 0xff
    && image[image.byteLength - 2] === 0xff
    && image[image.byteLength - 1] === 0xd9
    && await sha256Hex(image) === manifest.image_sha256;
}
