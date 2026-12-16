package com.example.jchat.data.local

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Base64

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
}
