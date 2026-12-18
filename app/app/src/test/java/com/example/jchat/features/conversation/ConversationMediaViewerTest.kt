package com.example.jchat.features.conversation

import com.example.jchat.data.local.LocalFileTransfer
import com.example.jchat.data.local.LocalMessage
import com.example.jchat.data.local.MessageEncryptionMode
import com.example.jchat.data.local.ChatMessagePayload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ConversationMediaViewerTest {
    @Test
    fun combinesImagesAndAvailableVideosInOriginalChronologicalOrder() {
        val items = buildConversationMediaContents(
            messages = listOf(
                image("image-1030", 10_300L),
                image("image-1110", 11_100L),
                image("image-1200", 12_000L)
            ),
            transfers = listOf(
                video("video-1035", 10_350L),
                video("video-1125", 11_250L),
                video("video-missing", 11_500L, privatePath = "missing")
            ),
            isVideoAvailable = { it.privatePath != "missing" }
        )

        assertEquals(
            listOf("image-1030", "video-1035", "image-1110", "video-1125", "image-1200"),
            items.map { it.id }
        )
    }

    @Test
    fun viewerSessionStartsAtTheSelectedMediaRatherThanTheFirstItem() {
        val items = buildConversationMediaContents(
            messages = listOf(image("before", 10L), image("selected", 20L), image("after", 30L)),
            transfers = emptyList(),
            isVideoAvailable = { true }
        )

        val session = conversationMediaViewerSession(items, "selected")

        assertNotNull(session)
        assertEquals("selected", session?.initialItemId)
        assertEquals(1, session?.items?.indexOfFirst { it.id == session.initialItemId })
        assertNull(conversationMediaViewerSession(items, "not-in-conversation"))
    }

    @Test
    fun combinesStickerAndGifMessagesWithTheVisualMediaCollection() {
        val sticker = image("sticker", 10L).copy(
            plaintext = ChatMessagePayload.STICKER_PLACEHOLDER
        )
        val gif = image("gif", 20L).copy(
            plaintext = ChatMessagePayload.GIF_PLACEHOLDER
        )

        val items = buildConversationMediaContents(
            messages = listOf(gif, sticker),
            transfers = emptyList(),
            isVideoAvailable = { true }
        )

        assertEquals(listOf("sticker", "gif"), items.map { it.id })
        assertEquals(
            listOf(VisualMediaKind.STICKER, VisualMediaKind.GIF),
            items.map { (it as ConversationMediaContent.Image).kind }
        )
    }

    private fun image(id: String, createdAt: Long) = LocalMessage(
        id = id,
        senderIdentityRef = "local",
        senderDeviceId = "device-local",
        createdAt = createdAt,
        clientCreatedAt = createdAt,
        senderSequence = createdAt,
        acceptedAt = null,
        deliveredAt = null,
        serverSequence = null,
        plaintext = ChatMessagePayload.IMAGE_PLACEHOLDER,
        deliveryState = "DELIVERED",
        readAt = null,
        isMine = true,
        encryptionMode = MessageEncryptionMode.PLAINTEXT
    )

    private fun video(
        id: String,
        createdAt: Long,
        privatePath: String = "conversation/$id.mp4"
    ) = LocalFileTransfer(
        transferId = id,
        serverOrigin = "https://chat.example",
        localAccountId = "account",
        conversationId = "conversation",
        remoteIdentityId = "remote",
        remoteDeviceId = "remote-device",
        fileName = "$id.mp4",
        mimeType = "video/mp4",
        fileSize = 100L,
        totalChunks = 1,
        chunkSize = 100,
        fileSha256 = "a".repeat(64),
        direction = "RECEIVE",
        state = "COMPLETE",
        privatePath = privatePath,
        createdAt = createdAt,
        updatedAt = createdAt
    )
}
