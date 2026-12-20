package org.benchmark.identity;

import com.google.firebase.messaging.AndroidConfig;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IncomingCallPushTest {
    @Test
    void createsHighPriorityVoicePushWithBoundedTtlAndMinimalData() {
        UUID callId = UUID.randomUUID();
        UUID recipientIdentityId = UUID.randomUUID();
        UUID recipientDeviceId = UUID.randomUUID();
        UUID senderIdentityId = UUID.randomUUID();
        UUID senderDeviceId = UUID.randomUUID();

        FirebasePushSender.IncomingCallPayload payload = FirebasePushSender.incomingCallPayload(
                callId,
                recipientIdentityId,
                recipientDeviceId,
                senderIdentityId,
                senderDeviceId,
                "VOICE",
                1_700_000_000_000L,
                1_700_000_030_000L,
                1_700_000_009_000L);

        assertEquals(AndroidConfig.Priority.HIGH, payload.priority());
        assertEquals(16_000L, payload.ttlMillis());
        assertEquals(Map.of(
                "kind", "call_invite",
                "call_id", callId.toString(),
                "recipient_identity_id", recipientIdentityId.toString(),
                "recipient_device_id", recipientDeviceId.toString(),
                "sender_identity_id", senderIdentityId.toString(),
                "sender_device_id", senderDeviceId.toString(),
                "call_type", "VOICE",
                "created_at", "1700000000000",
                "expires_at", "1700000030000"), payload.data());
        assertFalse(payload.data().containsKey("sdp"));
        assertFalse(payload.data().containsKey("ice"));
    }

    @Test
    void rejectsExpiredOverlongAndNonVoicePushRequests() {
        UUID callId = UUID.randomUUID();
        UUID recipientIdentityId = UUID.randomUUID();
        UUID recipientDeviceId = UUID.randomUUID();
        UUID senderIdentityId = UUID.randomUUID();
        UUID senderDeviceId = UUID.randomUUID();
        long now = 1_700_000_000_000L;

        assertFalse(RealtimePushNotificationResource.validCallPendingRequest(
                request(callId, recipientIdentityId, recipientDeviceId, senderIdentityId,
                        senderDeviceId, "VOICE", now, now),
                now));
        assertFalse(RealtimePushNotificationResource.validCallPendingRequest(
                request(callId, recipientIdentityId, recipientDeviceId, senderIdentityId,
                        senderDeviceId, "VOICE", now, now + 300_001),
                now));
        assertFalse(RealtimePushNotificationResource.validCallPendingRequest(
                request(callId, recipientIdentityId, recipientDeviceId, senderIdentityId,
                        senderDeviceId, "VIDEO", now, now + 30_000),
                now));
        assertTrue(RealtimePushNotificationResource.validCallPendingRequest(
                request(callId, recipientIdentityId, recipientDeviceId, senderIdentityId,
                        senderDeviceId, "VOICE", now, now + 30_000),
                now));
    }

    private static RealtimePushNotificationResource.CallPendingRequest request(
            UUID callId,
            UUID recipientIdentityId,
            UUID recipientDeviceId,
            UUID senderIdentityId,
            UUID senderDeviceId,
            String callType,
            long createdAt,
            long expiresAt) {
        return new RealtimePushNotificationResource.CallPendingRequest(
                callId,
                recipientIdentityId,
                recipientDeviceId,
                senderIdentityId,
                senderDeviceId,
                callType,
                createdAt,
                expiresAt);
    }
}
