package com.example.jchat.data.local

import org.junit.Assert.assertEquals
import org.junit.Test

class MessageOrderingTest {
    @Test
    fun ordersByOriginalTimeThenSenderDeviceSequenceAndId() {
        val messages = listOf(
            message("b", 2_000L, "identity-b", "device-b", 1L),
            message("a", 1_000L, "identity-b", "device-b", 2L),
            message("c", 1_000L, "identity-a", "device-a", 1L),
            message("d", 1_000L, "identity-a", "device-a", 1L)
        )

        assertEquals(
            listOf("c", "d", "a", "b"),
            messages.sortedByMessageOrder().map { it.id }
        )
    }

    @Test
    fun keepsOriginalCreationTimeWhenDeliveryIsLater() {
        val message = message(
            id = "message",
            createdAt = 1_700_000_000_000L,
            senderIdentity = "identity",
            senderDevice = "device",
            sequence = 3L,
            deliveredAt = 1_700_000_001_200L
        )

        assertEquals(1_700_000_000_000L, message.clientCreatedAt)
        assertEquals(1_700_000_001_200L, message.deliveredAt)
    }

    @Test
    fun ordersFivePendingMessagesAndCrossDeviceMessagesDeterministically() {
        val messages = listOf(
            message("a5", 5_000L, "identity-b", "device-b", 1L),
            message("a1", 1_000L, "identity-a", "device-a", 1L),
            message("a4", 4_000L, "identity-a", "device-a", 4L),
            message("a2", 2_000L, "identity-a", "device-a", 2L),
            message("a3", 3_000L, "identity-a", "device-a", 3L)
        )

        assertEquals(
            listOf("a1", "a2", "a3", "a4", "a5"),
            messages.sortedByMessageOrder().map { it.id }
        )
    }

    private fun message(
        id: String,
        createdAt: Long,
        senderIdentity: String,
        senderDevice: String,
        sequence: Long,
        deliveredAt: Long? = null
    ) = LocalMessage(
        id = id,
        senderIdentityRef = senderIdentity,
        senderDeviceId = senderDevice,
        createdAt = createdAt,
        clientCreatedAt = createdAt,
        senderSequence = sequence,
        acceptedAt = createdAt + 100L,
        deliveredAt = deliveredAt,
        serverSequence = null,
        plaintext = id,
        deliveryState = "DELIVERED",
        readAt = null,
        isMine = false
    )
}
