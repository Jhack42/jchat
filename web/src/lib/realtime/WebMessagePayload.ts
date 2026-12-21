export type WebMessagePayload = {
  messageType: "TEXT" | "IMAGE";
  text: string;
  imageDataUrl?: string;
  imageSizeBytes?: number;
};

export const WEB_IMAGE_PLACEHOLDER = "[Imagen]";
export const WEB_DELETED_MESSAGE_PLACEHOLDER = "Este mensaje fue eliminado";

const imageHeader = new TextEncoder().encode("JCHAT_IMAGE_V1\n");
const maxImageBytes = 190 * 1024;

export function decodeWebMessagePayload(payloadBase64: string): WebMessagePayload {
  const normalized = payloadBase64.replace(/-/g, "+").replace(/_/g, "/");
  const padded = normalized.padEnd(Math.ceil(normalized.length / 4) * 4, "=");
  const binary = atob(padded);
  const bytes = Uint8Array.from(binary, (character) => character.charCodeAt(0));
  const isImage = imageHeader.every((byte, index) => bytes[index] === byte);

  if (!isImage) {
    return {
      messageType: "TEXT",
      text: new TextDecoder().decode(bytes),
    };
  }

  const imageBinary = binary.slice(imageHeader.length);
  const jpegBytes = bytes.subarray(imageHeader.length);
  const isJpeg = jpegBytes.length >= 4
    && jpegBytes[0] === 0xff
    && jpegBytes[1] === 0xd8
    && jpegBytes[jpegBytes.length - 2] === 0xff
    && jpegBytes[jpegBytes.length - 1] === 0xd9;
  const isValidImage = isJpeg && jpegBytes.length <= maxImageBytes;

  return {
    messageType: "IMAGE",
    text: WEB_IMAGE_PLACEHOLDER,
    imageDataUrl: isValidImage
      ? `data:image/jpeg;base64,${btoa(imageBinary)}`
      : undefined,
    imageSizeBytes: isValidImage ? jpegBytes.length : undefined,
  };
}
