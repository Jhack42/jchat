import type { PersistedWebMessage } from "./WebOperationStore";

type CaptionCandidate = Pick<
  PersistedWebMessage,
  "operationId" | "senderIdentityId" | "messageType" | "text" | "clientCreatedAt" | "deletedForEveryone"
>;

const imageCaptionWindowMs = 2 * 60 * 1000;

export function groupAdjacentImageCaptions(messages: CaptionCandidate[]) {
  const captionByImage = new Map<string, CaptionCandidate>();
  const captionOperationIds = new Set<string>();
  const imageByCaption = new Map<string, CaptionCandidate>();

  for (let index = 0; index < messages.length - 1; index += 1) {
    const image = messages[index];
    const caption = messages[index + 1];
    const elapsed = caption.clientCreatedAt - image.clientCreatedAt;
    if (
      image.messageType === "IMAGE"
      && !image.deletedForEveryone
      && caption.messageType === "TEXT"
      && !caption.deletedForEveryone
      && caption.senderIdentityId === image.senderIdentityId
      && elapsed >= 0
      && elapsed <= imageCaptionWindowMs
      && caption.text.trim().length > 0
    ) {
      captionByImage.set(image.operationId, caption);
      captionOperationIds.add(caption.operationId);
      imageByCaption.set(caption.operationId, image);
      index += 1;
    }
  }

  return { captionByImage, captionOperationIds, imageByCaption };
}
