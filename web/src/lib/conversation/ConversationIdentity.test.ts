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

  it("matches the Android direct conversation vector", async () => {
    const identityA =
      "jchat:identity:v1:ed25519-sha256:cs1uhCLEB_ttCYaQ8RMLfe1-wvf14dML2dUh8BU2N5M";
    const identityB =
      "jchat:identity:v1:ed25519-sha256:dYd7tB05O1-4RVzmDs2N2gAdBjFklrFN-n-JVlbuyko";

    await expect(directConversationId(
      "https://JCHAT.example/",
      identityB,
      identityA,
    )).resolves.toBe("direct:v1:-NBZsI85XnKHle8KKs-7G8EGI5YPl6rii6W7g92t6UA");
  });
});
