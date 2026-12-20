export async function readApiJson<T = unknown>(
  response: Response,
  operation: string,
): Promise<T> {
  const body = await response.text();
  const responseInfo =
    `HTTP ${response.status}; Content-Type: ${response.headers.get("content-type") ?? "no indicado"}`;
  if (!body.trim()) {
    throw new Error(`${operation}: el servidor devolvió una respuesta vacía (${responseInfo}).`);
  }

  let parsed: unknown;
  try {
    parsed = JSON.parse(body);
  } catch (error) {
    if (error instanceof SyntaxError) {
      throw new Error(`${operation}: el servidor no devolvió JSON válido (${responseInfo}).`);
    }
    throw error;
  }
  if (typeof parsed !== "object" || parsed === null) {
    throw new Error(`${operation}: la respuesta JSON tiene un formato inválido (${responseInfo}).`);
  }
  return parsed as T;
}
