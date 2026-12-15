package com.example.jchat.data.realtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import com.example.jchat.data.realtime.RealtimeInboundEvent

class RealtimePresenceClientTest {
    private val client = RealtimePresenceClient()

    @Test
    fun buildsWebSocketUrlThroughNginxForHttpOrigin() {
        assertEquals(
            "ws://192.168.1.51:8080/ws",
            client.webSocketUrl("http://192.168.1.51:8080")
        )
    }

    @Test
    fun buildsSecureWebSocketUrlForHttpsOrigin() {
        assertEquals(
            "wss://chat.example.com/ws",
            client.webSocketUrl("https://chat.example.com")
        )
    }

    @Test
    fun parsesDeliveryAcknowledgmentAndReadEvents() {
        val delivery = client.parseInboundEvent(
            """{"type":"delivery","message_id":"00000000-0000-4000-8000-000000000001","sender_identity_id":"00000000-0000-4000-8000-000000000002","sender_device_id":"00000000-0000-4000-8000-000000000003","encrypted_payload":"aGVsbG8"}"""
        )
        assertEquals(
            RealtimeInboundEvent.Delivery(
                "00000000-0000-4000-8000-000000000001",
                "00000000-0000-4000-8000-000000000002",
                "00000000-0000-4000-8000-000000000003",
                "aGVsbG8"
            ),
            delivery
        )

        val acknowledgment = client.parseInboundEvent(
            """{"type":"acknowledgment","message_id":"00000000-0000-4000-8000-000000000001","recipient_identity_id":"00000000-0000-4000-8000-000000000002","recipient_device_id":"00000000-0000-4000-8000-000000000003","status":"delivered"}"""
        )
        assertEquals(
            RealtimeInboundEvent.Acknowledgment(
                "00000000-0000-4000-8000-000000000001",
                "00000000-0000-4000-8000-000000000002",
                "00000000-0000-4000-8000-000000000003",
                "delivered"
            ),
            acknowledgment
        )

        val read = client.parseInboundEvent(
            """{"type":"read","message_id":"00000000-0000-4000-8000-000000000001","sender_identity_id":"00000000-0000-4000-8000-000000000002","sender_device_id":"00000000-0000-4000-8000-000000000003"}"""
        )
        assertEquals(
            RealtimeInboundEvent.Read(
                "00000000-0000-4000-8000-000000000001",
                "00000000-0000-4000-8000-000000000002",
                "00000000-0000-4000-8000-000000000003"
            ),
            read
        )

        val recipientOnline = client.parseInboundEvent(
            """{"type":"recipient_online","recipient_identity_id":"00000000-0000-4000-8000-000000000002","recipient_device_id":"00000000-0000-4000-8000-000000000003"}"""
        )
        assertEquals(
            RealtimeInboundEvent.RecipientOnline(
                "00000000-0000-4000-8000-000000000002",
                "00000000-0000-4000-8000-000000000003"
            ),
            recipientOnline
        )
    }

    @Test
    fun acknowledgmentStatusesKeepTheExpectedDeliveryStateSemantics() {
        val accepted = client.parseInboundEvent(
            """{"type":"acknowledgment","message_id":"00000000-0000-4000-8000-000000000001","recipient_identity_id":"00000000-0000-4000-8000-000000000002","recipient_device_id":"00000000-0000-4000-8000-000000000003","status":"accepted"}"""
        ) as RealtimeInboundEvent.Acknowledgment
        val offline = client.parseInboundEvent(
            """{"type":"acknowledgment","message_id":"00000000-0000-4000-8000-000000000001","recipient_identity_id":"00000000-0000-4000-8000-000000000002","recipient_device_id":"00000000-0000-4000-8000-000000000003","status":"recipient_offline"}"""
        ) as RealtimeInboundEvent.Acknowledgment

        assertEquals("accepted", accepted.status)
        assertEquals("recipient_offline", offline.status)
        assertTrue(accepted.status != offline.status)
    }
}
