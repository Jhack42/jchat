export function normalizeServerOrigin(serverOrigin: string): string {
  return new URL(serverOrigin.trim()).origin.toLowerCase().replace(/\/+$/, "");
}

export function validateIdentityRef(identityRef: string): void {
  const prefix = "jchat:identity:v1:ed25519-sha256:";
  if (!identityRef.startsWith(prefix)) {
    throw new Error("Referencia de identidad no válida.");
  }
  const encoded = identityRef.slice(prefix.length);
  if (encoded.length !== 43 || !/^[A-Za-z0-9_-]+$/.test(encoded)) {
    throw new Error("Huella de identidad no válida.");
  }
}

export async function directConversationId(
  serverOrigin: string,
  identityRefA: string,
  identityRefB: string,
): Promise<string> {
  validateIdentityRef(identityRefA);
  validateIdentityRef(identityRefB);
  const principalA =
    `server=${normalizeServerOrigin(serverOrigin)}\nidentity_ref=${identityRefA}`;
  const principalB =
    `server=${normalizeServerOrigin(serverOrigin)}\nidentity_ref=${identityRefB}`;
  const principals = [principalA, principalB].sort();
  const input = new TextEncoder().encode(`${principals[0]}\n${principals[1]}`);
  const digest = await crypto.subtle.digest("SHA-256", input);
  const bytes = new Uint8Array(digest);
  let binary = "";
  for (const byte of bytes) binary += String.fromCharCode(byte);
  const encoded = btoa(binary)
    .replace(/\+/g, "-")
    .replace(/\//g, "_")
    .replace(/=+$/, "");
  return `direct:v1:${encoded}`;
}
