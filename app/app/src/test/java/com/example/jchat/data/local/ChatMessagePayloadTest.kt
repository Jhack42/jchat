package com.example.jchat.data.local

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64
import java.util.UUID

class ChatMessagePayloadTest {
    @Test
    fun imagePayloadRoundTripsAndFitsRealtimeLimit() {
        val image = ByteArray(ChatMessagePayload.MAX_IMAGE_BYTES) { (it % 251).toByte() }

        val payload = ChatMessagePayload.encodeImage(image)

        assertEquals(ChatMessagePayload.IMAGE_PLACEHOLDER, ChatMessagePayload.displayText(payload))
        assertArrayEquals(image, ChatMessagePayload.imageBytes(payload))
        assert(Base64.getUrlEncoder().withoutPadding().encodeToString(payload).length < 262_144)
    }

    @Test
    fun textPayloadRemainsTextAndCannotBeReadAsAnImage() {
        val payload = "mensaje normal".toByteArray(Charsets.UTF_8)

        assertEquals("mensaje normal", ChatMessagePayload.displayText(payload))
        assertNull(ChatMessagePayload.imageBytes(payload))
    }

    @Test
    fun imagePayloadRejectsDataAboveConfiguredLimit() {
        val oversizedImage = ByteArray(ChatMessagePayload.MAX_IMAGE_BYTES + 1)

        val error = runCatching { ChatMessagePayload.encodeImage(oversizedImage) }.exceptionOrNull()

        assertNotNull(error)
    }

    @Test
    fun stickerPayloadRoundTripsWithHashAndRealtimeSizeLimit() {
        val image = ByteArray(170_000) { (it % 239).toByte() }

        val payload = ChatMessagePayload.encodeSticker(image, "PNG", 512, 512)
        val decoded = requireNotNull(ChatMessagePayload.decodeSticker(payload))

        assertEquals(ChatMessagePayload.STICKER_PLACEHOLDER, ChatMessagePayload.displayText(payload))
        assertEquals("PNG", decoded.format)
        assertEquals(512, decoded.width)
        assertEquals(512, decoded.height)
        assertArrayEquals(image, decoded.bytes)
        assertEquals(ChatMessagePayload.sha256(image), decoded.sha256)
        assertTrue(
            Base64.getUrlEncoder().withoutPadding().encodeToString(payload).length <=
                ChatMessagePayload.MAX_REALTIME_PAYLOAD_CHARS
        )
    }

    @Test
    fun stickerPayloadRejectsInvalidHashAndOversizedRealtimeFrames() {
        val payload = ChatMessagePayload.encodeSticker(byteArrayOf(1, 2, 3), "PNG", 8, 8)
        payload[payload.lastIndex] = 4
        val invalidHash = runCatching { ChatMessagePayload.decodeSticker(payload) }.exceptionOrNull()
        val tooLarge = runCatching {
            ChatMessagePayload.encodeSticker(ByteArray(200_000), "PNG", 512, 512)
        }.exceptionOrNull()

        assertNotNull(invalidHash)
        assertNotNull(tooLarge)
    }

    @Test
    fun stickerReferenceRemainsAStickerPlaceholder() {
        val payload = ChatMessagePayload.stickerReference(UUID.randomUUID().toString())

        assertEquals(ChatMessagePayload.STICKER_PLACEHOLDER, ChatMessagePayload.displayText(payload))
        assertTrue(ChatMessagePayload.isStickerReference(payload))
    }

    @Test
    fun gifPayloadRoundTripsWithHashDimensionsAndRealtimeLimit() {
        val gif = gifBytes(1024 * 1024)

        val payload = ChatMessagePayload.encodeGif(gif)
        val decoded = requireNotNull(ChatMessagePayload.decodeGif(payload))

        assertEquals(ChatMessagePayload.GIF_PLACEHOLDER, ChatMessagePayload.displayText(payload))
        assertEquals(1, decoded.width)
        assertEquals(1, decoded.height)
        assertEquals(ChatMessagePayload.sha256(gif), decoded.sha256)
        assertArrayEquals(gif, decoded.bytes)
        assertTrue(gif.size > ChatMessagePayload.MAX_REALTIME_PAYLOAD_CHARS * 3 / 4)
        assertTrue(
            Base64.getUrlEncoder().withoutPadding().encodeToString(payload).length <=
                ChatMessagePayload.MAX_GIF_REALTIME_PAYLOAD_CHARS
        )
        assertEquals(
            ChatMessagePayload.MAX_GIF_FILE_BYTES,
            ChatMessagePayload.maxGifImageBytes(1, 1)
        )
    }

    @Test
    fun acceptsGifAtTenMebibyteLimit() {
        val payload = ChatMessagePayload.encodeGif(
            gifBytes(ChatMessagePayload.MAX_GIF_FILE_BYTES)
        )

        assertTrue(
            ChatMessagePayload.encodedPayloadSize(payload.size) <=
                ChatMessagePayload.MAX_GIF_REALTIME_PAYLOAD_CHARS
        )
    }

    @Test
    fun gifPayloadRejectsInvalidHashDimensionsAndOversizedData() {
        val payload = ChatMessagePayload.encodeGif(gifBytes(32))
        payload[payload.lastIndex - 1] = 1
        val invalidHash = runCatching { ChatMessagePayload.decodeGif(payload) }.exceptionOrNull()
        val invalidDimensions = runCatching {
            ChatMessagePayload.gifDimensions(gifBytes(32, width = 1281, height = 1))
        }.exceptionOrNull()
        val tooLarge = runCatching {
            ChatMessagePayload.encodeGif(
                gifBytes(ChatMessagePayload.maxGifImageBytes(1, 1) + 1)
            )
        }.exceptionOrNull()

        assertNotNull(invalidHash)
        assertNotNull(invalidDimensions)
        assertNotNull(tooLarge)
    }

    @Test
    fun gifReferencesUseGifPlaceholderWithoutEmbeddingMedia() {
        val reference = ChatMessagePayload.gifReference(UUID.randomUUID().toString())

        assertEquals(ChatMessagePayload.GIF_PLACEHOLDER, ChatMessagePayload.displayText(reference))
        assertTrue(ChatMessagePayload.isGifReference(reference))
    }

    private fun gifBytes(size: Int, width: Int = 1, height: Int = 1): ByteArray =
        ByteArray(size).apply {
            require(size >= 11)
            this[0] = 0x47
            this[1] = 0x49
            this[2] = 0x46
            this[3] = 0x38
            this[4] = 0x39
            this[5] = 0x61
            this[6] = (width and 0xff).toByte()
            this[7] = (width shr 8).toByte()
            this[8] = (height and 0xff).toByte()
            this[9] = (height shr 8).toByte()
            this[lastIndex] = 0x3b
        }
}
