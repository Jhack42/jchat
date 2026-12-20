package com.example.jchat.data.push

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class IncomingCallPushTest {
    @Test
    fun parsesMinimalVoiceInvite() {
        val invite = IncomingCallPush.parse(
            mapOf(
                "kind" to "call_invite",
                "call_id" to CALL_ID,
                "sender_identity_id" to SENDER_ID,
                "recipient_identity_id" to RECIPIENT_ID,
                "recipient_device_id" to DEVICE_ID,
                "call_type" to "VOICE",
                "expires_at" to "5000"
            ),
            now = 1000
        )

        assertEquals(CALL_ID, invite?.callId)
        assertEquals(DEVICE_ID, invite?.recipientDeviceId)
        assertEquals("VOICE", invite?.callType)
        assertEquals(5000L, invite?.expiresAt)
    }

    @Test
    fun rejectsExpiredOrMalformedInvite() {
        val validData = mapOf(
            "kind" to "call_invite",
            "call_id" to CALL_ID,
            "sender_identity_id" to SENDER_ID,
            "recipient_identity_id" to RECIPIENT_ID,
            "call_type" to "VOICE",
            "expires_at" to "1000"
        )

        assertNull(IncomingCallPush.parse(validData, now = 1000))
        assertNull(
            IncomingCallPush.parse(
                validData + ("recipient_device_id" to "not-a-device-id"),
                now = 0
            )
        )
        assertNull(
            IncomingCallPush.parse(
                validData + ("call_type" to "VIDEO"),
                now = 0
            )
        )
    }

    private companion object {
        const val CALL_ID = "00000000-0000-0000-0000-000000000001"
        const val SENDER_ID = "00000000-0000-0000-0000-000000000002"
        const val RECIPIENT_ID = "00000000-0000-0000-0000-000000000003"
        const val DEVICE_ID = "00000000-0000-0000-0000-000000000004"
    }
}
