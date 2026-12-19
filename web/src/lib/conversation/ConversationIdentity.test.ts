import { beforeAll, describe, expect, it, vi } from "vitest";
import { directConversationId } from "./ConversationIdentity";

describe("direct conversation identity", () => {
  beforeAll(() => {
    vi.stubGlobal("crypto", globalThis.crypto);
  });

  it("orders principals deterministically", async () => {
    const identityA = "jchat:identity:v1:ed25519-sha256:" + "A".repeat(43);
    const identityB = "jchat:identity:v1:ed25519-sha256:" + "B".repeat(43);

    await expect(directConversationId("https://JCHAT.example/", identityA, identityB))
      .resolves.toBe(await directConversationId(
        "https://jchat.example",
        identityB,
        identityA,
      ));
  });

  it("uses direct:v1 format", async () => {
    const identity = "jchat:identity:v1:ed25519-sha256:" + "C".repeat(43);
    await expect(directConversationId("https://jchat.example", identity, identity))
      .resolves.toMatch(/^direct:v1:[A-Za-z0-9_-]+$/);
  });
});
