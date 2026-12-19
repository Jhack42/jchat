package com.example.jchat.data.auth

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IdentityProtocolTest {
    @Test
    fun directConversationIdMatchesTheSharedWebVector() {
        val identityA = IdentityRef.fromPublicKey(ByteArray(32) { 1 })
        val identityB = IdentityRef.fromPublicKey(ByteArray(32) { 2 })

        assertEquals(
            "direct:v1:-NBZsI85XnKHle8KKs-7G8EGI5YPl6rii6W7g92t6UA",
            IdentityRef.directConversationId(
                "https://JCHAT.example/",
                identityB,
                identityA
            )
        )
    }

    @Test
    fun directConversationIdIsDeterministicAndStableAcrossDeviceOrder() {
        val identityA = IdentityRef.fromPublicKey(ByteArray(32) { 1 })
        val identityB = IdentityRef.fromPublicKey(ByteArray(32) { 2 })

        val first = IdentityRef.directConversationId(
            "https://JCHAT.example/",
            identityA,
            identityB,
        )
        val second = IdentityRef.directConversationId(
            "https://jchat.example",
            identityB,
            identityA,
        )

        assertEquals(first, second)
        assertTrue(first.startsWith("direct:v1:"))
    }
    @Test
    fun encodesTheSameCanonicalBootstrapMessageAsQuarkus() {
        val publicKey = hex("2ce0635315a7907573d65329369491129e4e20cea234f08c4ce300c82cf6cf95")
        val expected = (
            "JCHAT_IDENTITY_BOOTSTRAP_V2\n" +
                "user_id=42\n" +
                "identity_id=00000000-0000-4000-8000-000000000002\n" +
                "challenge_id=00000000-0000-4000-8000-000000000001\n" +
                "nonce=AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE\n" +
                "identity_public_key=LOBjUxWnkHVz1lMpNpSREp5OIM6iNPCMTOMAyCz2z5U\n" +
                "device_public_key=LOBjUxWnkHVz1lMpNpSREp5OIM6iNPCMTOMAyCz2z5U\n" +
                "device_id=00000000-0000-4000-8000-000000000003\n" +
                "device_encryption_public_key=\n" +
                "server_id=00000000-0000-4000-8000-000000000004\n" +
                "expires_at=1893456000\n"
            ).toByteArray(Charsets.UTF_8)

        assertArrayEquals(
            expected,
            IdentityProtocol.identityBootstrapMessage(
                userId = "42",
                identityId = "00000000-0000-4000-8000-000000000002",
                challengeId = "00000000-0000-4000-8000-000000000001",
                nonce = "AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE",
                identityPublicKey = publicKey,
                devicePublicKey = publicKey,
                deviceId = "00000000-0000-4000-8000-000000000003",
                deviceEncryptionPublicKey = null,
                serverId = "00000000-0000-4000-8000-000000000004",
                expiresAt = 1_893_456_000
            )
        )
    }

    private fun hex(value: String): ByteArray =
        value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
