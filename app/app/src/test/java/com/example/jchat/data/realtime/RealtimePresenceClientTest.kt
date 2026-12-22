package com.example.jchat.data.realtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.example.jchat.data.realtime.RealtimeInboundEvent

class RealtimePresenceClientTest {
    private val client = RealtimePresenceClient()

    @Test
    fun buildsWebSocketUrlThroughNginxForHttpOrigin() {
        assertEquals(
            "ws://jchat.jakdev.com/ws",
            client.webSocketUrl("http://jchat.jakdev.com")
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
            """{"type":"delivery","message_id":"00000000-0000-4000-8000-000000000001","conversation_id":"conversation-1","sender_identity_id":"00000000-0000-4000-8000-000000000002","sender_device_id":"00000000-0000-4000-8000-000000000003","encrypted_payload":"aGVsbG8","client_created_at":1700000000000,"sender_sequence":4,"accepted_at":1700000000100}"""
        )
        assertEquals(
            RealtimeInboundEvent.Delivery(
                "00000000-0000-4000-8000-000000000001",
                "00000000-0000-4000-8000-000000000001",
                "conversation-1",
                "00000000-0000-4000-8000-000000000002",
                "00000000-0000-4000-8000-000000000003",
                "aGVsbG8",
                1700000000000,
                4,
                1700000000100
            ),
            delivery
        )

        val acknowledgment = client.parseInboundEvent(
            """{"type":"acknowledgment","message_id":"00000000-0000-4000-8000-000000000001","operation_id":"00000000-0000-4000-8000-000000000001","sender_identity_id":"00000000-0000-4000-8000-000000000002","sender_device_id":"00000000-0000-4000-8000-000000000003","recipient_identity_id":"00000000-0000-4000-8000-000000000002","recipient_device_id":"00000000-0000-4000-8000-000000000003","status":"delivered","accepted_at":1700000000100}"""
        )
        assertEquals(
            RealtimeInboundEvent.Acknowledgment(
                "00000000-0000-4000-8000-000000000001",
                "00000000-0000-4000-8000-000000000001",
                "00000000-0000-4000-8000-000000000002",
                "00000000-0000-4000-8000-000000000003",
                "00000000-0000-4000-8000-000000000002",
                "00000000-0000-4000-8000-000000000003",
                "delivered",
                1700000000100
            ),
            acknowledgment
        )

        val read = client.parseInboundEvent(
            """{"type":"read","message_id":"00000000-0000-4000-8000-000000000001","sender_identity_id":"00000000-0000-4000-8000-000000000002","sender_device_id":"00000000-0000-4000-8000-000000000003"}"""
        )
        assertEquals(
            RealtimeInboundEvent.Read(
                "00000000-0000-4000-8000-000000000001",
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
    fun parsesFileTransferOffersAndAcknowledgedChunkLists() {
        val offer = client.parseInboundEvent(
            """{"type":"file_transfer_offer","transfer_id":"00000000-0000-4000-8000-000000000001","conversation_id":"conversation-1","sender_identity_id":"00000000-0000-4000-8000-000000000002","sender_device_id":"00000000-0000-4000-8000-000000000003","recipient_identity_id":"00000000-0000-4000-8000-000000000004","recipient_device_id":"00000000-0000-4000-8000-000000000005","file_name":"sample.pdf","mime_type":"application/pdf","file_size":42,"total_chunks":1,"chunk_size":262144,"file_sha256":"${"a".repeat(64)}","client_created_at":1700000000000}"""
        )
        assertTrue(offer is RealtimeInboundEvent.FileTransferOffer)
        assertEquals(1_700_000_000_000L, (offer as RealtimeInboundEvent.FileTransferOffer).clientCreatedAt)
        val legacyOffer = client.parseInboundEvent(
            """{"type":"file_transfer_offer","transfer_id":"00000000-0000-4000-8000-000000000001","conversation_id":"conversation-1","sender_identity_id":"00000000-0000-4000-8000-000000000002","sender_device_id":"00000000-0000-4000-8000-000000000003","recipient_identity_id":"00000000-0000-4000-8000-000000000004","recipient_device_id":"00000000-0000-4000-8000-000000000005","file_name":"sample.mp4","mime_type":"video/mp4","file_size":42,"total_chunks":1,"chunk_size":262144,"file_sha256":"${"a".repeat(64)}"}"""
        ) as RealtimeInboundEvent.FileTransferOffer
        assertNull(legacyOffer.clientCreatedAt)
        assertEquals(
            listOf(0, 3),
            (client.parseInboundEvent(
                """{"type":"file_transfer_accept","transfer_id":"00000000-0000-4000-8000-000000000001","recipient_identity_id":"00000000-0000-4000-8000-000000000004","recipient_device_id":"00000000-0000-4000-8000-000000000005","received_chunks":[0,3]}"""
            ) as RealtimeInboundEvent.FileTransferAccept).receivedChunks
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

    @Test
    fun parsesProfileAvatarPolicyAndDeliveryResults() {
        val policyResult = client.parseInboundEvent(
            """{"type":"profile_avatar_policy_result","status":"accepted"}"""
        ) as RealtimeInboundEvent.ProfileAvatarPolicyResult
        assertEquals("accepted", policyResult.status)

        val deliveryResult = client.parseInboundEvent(
            """{"type":"profile_avatar_result","request_id":"request-1","status":"delivered"}"""
        ) as RealtimeInboundEvent.ProfileAvatarResult
        assertEquals("request-1", deliveryResult.requestId)
        assertEquals("delivered", deliveryResult.status)
    }

    @Test
    fun parsesPublicUsernameUpdateEvents() {
        val update = client.parseInboundEvent(
            """{"type":"profile_name_updated","owner_identity_id":"00000000-0000-4000-8000-000000000001","owner_user_id":"42","owner_identity_ref":"jchat:identity:v1:ed25519-sha256:${"a".repeat(43)}","username":"nuevo_nombre","updated_at":1700000000000}"""
        ) as RealtimeInboundEvent.ProfileNameUpdated
        assertEquals("42", update.ownerUserId)
        assertEquals(
            "jchat:identity:v1:ed25519-sha256:${"a".repeat(43)}",
            update.ownerIdentityRef
        )
        assertEquals("nuevo_nombre", update.username)
        assertEquals(1_700_000_000_000L, update.updatedAt)

        val result = client.parseInboundEvent(
            """{"type":"profile_name_update_result","status":"accepted","queued_recipients":2}"""
        ) as RealtimeInboundEvent.ProfileNameUpdateResult
        assertEquals("accepted", result.status)
        assertEquals(2, result.queuedRecipients)
    }

    @Test
    fun parsesPrivateContactNameSyncEvents() {
        val request = client.parseInboundEvent(
            """{"type":"contact_names_sync_request","request_id":"00000000-0000-4000-8000-000000000004","requester_identity_id":"00000000-0000-4000-8000-000000000001","requester_device_id":"00000000-0000-4000-8000-000000000002"}"""
        ) as RealtimeInboundEvent.ContactNamesSyncRequest
        assertEquals("00000000-0000-4000-8000-000000000004", request.requestId)
        assertEquals("00000000-0000-4000-8000-000000000001", request.requesterIdentityId)
        assertEquals("00000000-0000-4000-8000-000000000002", request.requesterDeviceId)

        val state = client.parseInboundEvent(
            """{"type":"contact_names_sync_state","request_id":"00000000-0000-4000-8000-000000000004","owner_identity_id":"00000000-0000-4000-8000-000000000001","contacts":[{"contact_identity_id":"00000000-0000-4000-8000-000000000003","contact_identity_ref":"jchat:identity:v1:ed25519-sha256:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA","local_name":"Mi contacto"}]}"""
        ) as RealtimeInboundEvent.ContactNamesSyncState
        assertEquals("00000000-0000-4000-8000-000000000004", state.requestId)
        assertEquals("00000000-0000-4000-8000-000000000001", state.ownerIdentityId)
        assertEquals(
            listOf(
                ContactNameEntry(
                    "00000000-0000-4000-8000-000000000003",
                    "jchat:identity:v1:ed25519-sha256:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
                    "Mi contacto"
                )
            ),
            state.contacts
        )
    }

    @Test
    fun acknowledgmentMustMatchTheExpectedRecipientDevice() {
        val acknowledgment = RealtimeInboundEvent.Acknowledgment(
            messageId = "message",
            operationId = "operation",
            senderIdentityId = "sender",
            senderDeviceId = "sender-device",
            recipientIdentityId = "recipient",
            recipientDeviceId = "web-device",
            status = "delivered",
            acceptedAt = 123L
        )

        assertTrue(acknowledgment.isForRecipient("recipient", "web-device"))
        assertTrue(!acknowledgment.isForRecipient("recipient", "contact-device"))
    }

    @Test
    fun reconnectDelayUsesBackoffForShortConnectionsAndResetsAfterStableConnections() {
        assertEquals(
            2_000L,
            client.nextReconnectDelayMillis(1_000L, 10_000L)
        )
        assertEquals(
            30_000L,
            client.nextReconnectDelayMillis(20_000L, 10_000L)
        )
        assertEquals(
            1_000L,
            client.nextReconnectDelayMillis(30_000L, 60_000L)
        )
    }

    @Test
    fun parsesEphemeralMessageDeletionAndRecipientAcknowledgment() {
        val deletion = client.parseInboundEvent(
            """{"type":"message_deleted","message_id":"00000000-0000-4000-8000-000000000001","conversation_id":"conversation-1","sender_identity_id":"00000000-0000-4000-8000-000000000002","sender_device_id":"00000000-0000-4000-8000-000000000003","recipient_identity_id":"00000000-0000-4000-8000-000000000004","client_created_at":1700000000000,"deleted_at":1700000000100}"""
        )
        assertEquals(
            RealtimeInboundEvent.MessageDeleted(
                "00000000-0000-4000-8000-000000000001",
                "conversation-1",
                "00000000-0000-4000-8000-000000000002",
                "00000000-0000-4000-8000-000000000003",
                "00000000-0000-4000-8000-000000000004",
                1700000000000,
                1700000000100
            ),
            deletion
        )

        val acknowledgment = client.parseInboundEvent(
            """{"type":"message_deletion_ack","message_id":"00000000-0000-4000-8000-000000000001","status":"recipient_offline"}"""
        )
        assertEquals(
            RealtimeInboundEvent.MessageDeletionAcknowledgment(
                "00000000-0000-4000-8000-000000000001",
                "recipient_offline"
            ),
            acknowledgment
        )

        val confirmation = client.parseInboundEvent(
            """{"type":"message_deletion_confirmation","message_id":"00000000-0000-4000-8000-000000000001","sender_identity_id":"00000000-0000-4000-8000-000000000002","recipient_identity_id":"00000000-0000-4000-8000-000000000004","client_created_at":1700000000000,"deleted_at":1700000000100,"status":"deleted","diagnostic":"SQLiteException: test"}"""
        )
        assertEquals(
            RealtimeInboundEvent.MessageDeletionConfirmation(
                "00000000-0000-4000-8000-000000000001",
                "00000000-0000-4000-8000-000000000002",
                "00000000-0000-4000-8000-000000000004",
                1700000000000,
                1700000000100,
                "deleted",
                "SQLiteException: test"
            ),
            confirmation
        )

        assertEquals(
            RealtimeInboundEvent.Error(
                "invalid_message_deletion_confirmation",
                "La confirmación de eliminación no es válida"
            ),
            client.parseInboundEvent(
                """{"type":"error","code":"invalid_message_deletion_confirmation","message":"La confirmación de eliminación no es válida"}"""
            )
        )
    }

    @Test
    fun parsesVersionedCallEventsWithAuthenticatedSenderEnvelope() {
        val invite = client.parseInboundEvent(
            """{"type":"call_invite","protocol_version":1,"call_id":"00000000-0000-4000-8000-000000000001","event_id":"00000000-0000-4000-8000-000000000002","sender_identity_id":"00000000-0000-4000-8000-000000000003","sender_device_id":"00000000-0000-4000-8000-000000000004","recipient_identity_id":"00000000-0000-4000-8000-000000000005","recipient_device_id":"00000000-0000-4000-8000-000000000006","kind":"VOICE","created_at":1700000000000,"expires_at":1700000030000}"""
        ) as RealtimeInboundEvent.CallEvent

        assertEquals(CallEventType.INVITE, invite.signal.type)
        assertEquals("00000000-0000-4000-8000-000000000003", invite.signal.senderIdentityId)
        assertEquals("00000000-0000-4000-8000-000000000004", invite.signal.senderDeviceId)
        assertEquals("00000000-0000-4000-8000-000000000005", invite.signal.recipientIdentityId)
        assertEquals(CallKind.VOICE, invite.signal.kind)

        val eventTypes = listOf(
            "call_ringing",
            "call_accept",
            "call_reject",
            "call_busy",
            "call_offer",
            "call_answer",
            "ice_candidate",
            "call_end",
            "call_cancel",
            "call_termination_ack",
            "call_timeout",
            "call_connected",
            "call_invitation_cancelled"
        )
        eventTypes.forEach { type ->
            val parsed = client.parseInboundEvent(
                """{"type":"$type","protocol_version":1,"call_id":"00000000-0000-4000-8000-000000000001","event_id":"00000000-0000-4000-8000-000000000002","sender_identity_id":"00000000-0000-4000-8000-000000000003","sender_device_id":"00000000-0000-4000-8000-000000000004","recipient_identity_id":"00000000-0000-4000-8000-000000000005","recipient_device_id":"00000000-0000-4000-8000-000000000006","kind":"VIDEO","created_at":1700000000000,"expires_at":1700000030000,"payload":{"sdp":"kept in memory only"}}"""
            ) as RealtimeInboundEvent.CallEvent
            assertEquals(type, parsed.signal.type.wireValue)
            assertEquals("kept in memory only", parsed.signal.payload?.getString("sdp"))
        }

    }
}
