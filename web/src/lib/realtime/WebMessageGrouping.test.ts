import { describe, expect, it } from "vitest";
import { groupAdjacentImageCaptions } from "./WebMessageGrouping";

function message(
  operationId: string,
  messageType: "TEXT" | "IMAGE",
  senderIdentityId: string,
  clientCreatedAt: number,
  text: string,
) {
  return {
    operationId,
    messageType,
    senderIdentityId,
    clientCreatedAt,
    text,
  };
}

describe("groupAdjacentImageCaptions", () => {
  it("groups a nearby following text from the same sender with the image", () => {
    const image = message("image-1", "IMAGE", "sender-1", 1_000, "[Imagen]");
    const caption = message("caption-1", "TEXT", "sender-1", 2_000, "Hay tráfico");

    const result = groupAdjacentImageCaptions([image, caption]);

    expect(result.captionByImage.get("image-1")).toBe(caption);
    expect(result.captionOperationIds.has("caption-1")).toBe(true);
    expect(result.imageByCaption.get("caption-1")).toBe(image);
  });

  it("does not group text from another sender or outside the caption time window", () => {
    const image = message("image-1", "IMAGE", "sender-1", 1_000, "[Imagen]");
    const otherSender = message("text-1", "TEXT", "sender-2", 2_000, "Hola");
    const laterText = message("text-2", "TEXT", "sender-1", 122_000, "Después");

    expect(groupAdjacentImageCaptions([image, otherSender]).captionByImage.size).toBe(0);
    expect(groupAdjacentImageCaptions([image, laterText]).captionByImage.size).toBe(0);
  });
});
