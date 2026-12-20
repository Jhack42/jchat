package com.example.jchat.data.local

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class HistorySnapshotTest {
    @Test
    fun serializesStableMessageIdentityWithoutLocalAccountIdentifier() {
        val snapshot = HistorySnapshot(
            snapshotId = "snapshot",
            localAccountId = "private-local-account",
            localIdentityId = "identity",
            snapshotCutoffCursor = "42",
            conversations = listOf(
                HistorySnapshotConversation(
                    conversationId = "conversation",
                    serverOrigin = "https://chat.example",
                    kind = "DIRECT",
                    title = "Chat",
                    peerIdentityId = "peer",
                    peerDeviceId = "peer-device",
                    members = listOf("identity", "peer")
                )
            ),
            messages = listOf(
                HistorySnapshotMessage(
                    messageId = "message",
                    operationId = "operation",
                    conversationId = "conversation",
                    senderIdentityRef = "identity",
                    senderDeviceId = "android-device",
                    createdAt = 100,
                    clientCreatedAt = 99,
                    senderSequence = 12,
                    acceptedAt = 101,
                    deliveredAt = 102,
                    serverSequence = 13,
                    plaintext = "hello",
                    payloadBase64 = "AA",
                    deliveryState = "DELIVERED",
                    readAt = 103,
                    isMine = true,
                    encryptionMode = "DEVICE",
                    deletedForEveryone = false
                )
            )
        )

        val json = JSONObject(snapshot.toTransferBytes().toString(Charsets.UTF_8))
        val message = json.getJSONArray("messages").getJSONObject(0)

        assertFalse(json.has("localAccountId"))
        assertEquals("42", json.getString("snapshotCutoffCursor"))
        assertEquals("message", message.getString("messageId"))
        assertEquals("operation", message.getString("operationId"))
        assertEquals(99, message.getLong("clientCreatedAt"))
        assertEquals(12, message.getLong("senderSequence"))
    }
}
