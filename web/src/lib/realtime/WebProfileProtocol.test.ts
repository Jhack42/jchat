import { beforeEach, describe, expect, it, vi } from "vitest";
import { webcrypto } from "node:crypto";
import {
  isValidProfileAvatarManifest,
  isValidProfileAvatarPolicy,
  profileAvatarManifestHash,
  profileAvatarManifestSigningBytes,
  profileAvatarPolicySigningBytes,
  validateProfileAvatarImage,
  type ProfileAvatarManifest,
  type ProfileAvatarPolicy,
} from "./WebProfileProtocol";
import { encodeBase64Url, sha256Hex } from "./HistoryTransferProtocol";

const ownerRef = `jchat:identity:v1:ed25519-sha256:${"A".repeat(43)}`;
const secondRef = `jchat:identity:v1:ed25519-sha256:${"B".repeat(43)}`;
const avatarBytes = new Uint8Array([0xff, 0xd8, 0xff, 0x11, 0xff, 0xd9]);

function manifest(imageSha256: string): ProfileAvatarManifest {
  return {
    identity_ref: ownerRef,
    avatar_version: 2,
    update_id: "00000000-0000-4000-8000-000000000001",
    previous_manifest_hash: "a".repeat(64),
    status: "AVAILABLE",
    image_sha256: imageSha256,
    image_size_bytes: avatarBytes.byteLength,
    mime_type: "image/jpeg",
    updated_at: 1_700_000_000_000,
    signing_device_id: "00000000-0000-4000-8000-000000000002",
    signing_key_id: `dk1:${"C".repeat(43)}`,
  };
}

function policy(): ProfileAvatarPolicy {
  return {
    owner_identity_ref: ownerRef,
    policy_version: 1,
    previous_policy_hash: "",
    privacy_mode: "TLS_ONLY",
    recipient_identity_refs: [secondRef],
    signing_device_id: "00000000-0000-4000-8000-000000000002",
    signing_key_id: `dk1:${"C".repeat(43)}`,
  };
}

describe("WebProfileProtocol", () => {
  beforeEach(() => {
    vi.stubGlobal("crypto", webcrypto);
  });

  it("uses the same signed manifest and policy shape as mobile and Realtime", () => {
    const avatar = manifest("b".repeat(64));
    const avatarPolicy = policy();

    expect(isValidProfileAvatarManifest(avatar)).toBe(true);
    expect(isValidProfileAvatarPolicy(avatarPolicy)).toBe(true);
    expect(new TextDecoder().decode(profileAvatarManifestSigningBytes(avatar)))
      .toBe([
        "JCHAT_PROFILE_AVATAR_V1",
        ownerRef,
        "2",
        avatar.update_id,
        avatar.previous_manifest_hash,
        "AVAILABLE",
        avatar.image_sha256,
        String(avatar.image_size_bytes),
        "image/jpeg",
        String(avatar.updated_at),
        avatar.signing_device_id,
        avatar.signing_key_id,
      ].join("\n"));
    expect(new TextDecoder().decode(profileAvatarPolicySigningBytes(avatarPolicy)))
      .toContain(`${avatarPolicy.signing_key_id}\n${secondRef}`);
  });

  it("rejects image bytes unless they match the signed JPEG size and digest", async () => {
    const avatar = manifest(await sha256Hex(avatarBytes));

    expect(await validateProfileAvatarImage(avatar, avatarBytes)).toBe(true);
    expect(await validateProfileAvatarImage(
      avatar,
      new Uint8Array([...avatarBytes, 0]),
    )).toBe(false);
    expect(isValidProfileAvatarManifest({
      ...avatar,
      image_sha256: encodeBase64Url(avatarBytes),
    })).toBe(false);
  });

  it("rejects unsorted avatar recipients", () => {
    expect(isValidProfileAvatarPolicy({
      ...policy(),
      recipient_identity_refs: [secondRef, ownerRef],
    })).toBe(false);
  });

  it("hashes the manifest independently from its signing device fields", async () => {
    const first = manifest("b".repeat(64));
    const second = { ...first, signing_device_id: "00000000-0000-4000-8000-000000000003" };

    expect(await profileAvatarManifestHash(first))
      .toBe(await profileAvatarManifestHash(second));
  });
});
