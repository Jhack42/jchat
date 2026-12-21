import { describe, expect, it } from "vitest";
import { decodeWebMessagePayload, WEB_IMAGE_PLACEHOLDER } from "./WebMessagePayload";

function toBase64Url(bytes: Uint8Array) {
  const binary = Array.from(bytes, (byte) => String.fromCharCode(byte)).join("");
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

describe("decodeWebMessagePayload", () => {
  it("decodes a JChat JPEG payload into a renderable image", () => {
    const header = new TextEncoder().encode("JCHAT_IMAGE_V1\n");
    const jpeg = Uint8Array.of(0xff, 0xd8, 0xff, 0x00, 0xff, 0xd9);
    const payload = new Uint8Array(header.length + jpeg.length);
    payload.set(header);
    payload.set(jpeg, header.length);

    expect(decodeWebMessagePayload(toBase64Url(payload))).toEqual({
      messageType: "IMAGE",
      text: WEB_IMAGE_PLACEHOLDER,
      imageDataUrl: `data:image/jpeg;base64,${btoa(String.fromCharCode(...jpeg))}`,
      imageSizeBytes: jpeg.length,
    });
  });

  it("keeps image messages recognizable when their JPEG data is invalid", () => {
    const payload = new TextEncoder().encode("JCHAT_IMAGE_V1\nnot-a-jpeg");

    expect(decodeWebMessagePayload(toBase64Url(payload))).toEqual({
      messageType: "IMAGE",
      text: WEB_IMAGE_PLACEHOLDER,
      imageDataUrl: undefined,
      imageSizeBytes: undefined,
    });
  });

  it("decodes ordinary text payloads unchanged", () => {
    const payload = new TextEncoder().encode("Hola");

    expect(decodeWebMessagePayload(toBase64Url(payload))).toEqual({
      messageType: "TEXT",
      text: "Hola",
    });
  });
});
