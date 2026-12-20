package com.example.jchat.data.push

import java.util.UUID

internal data class IncomingCallPush(
    val callId: String,
    val senderIdentityId: String,
    val recipientIdentityId: String,
    val recipientDeviceId: String?,
    val callType: String,
    val expiresAt: Long
) {
    companion object {
        fun parse(data: Map<String, String>, now: Long): IncomingCallPush? {
            if (data["kind"] != "call_invite") return null

            val callId = data["call_id"]?.normalizedUuid() ?: return null
            val senderIdentityId = data["sender_identity_id"]?.normalizedUuid() ?: return null
            val recipientIdentityId =
                data["recipient_identity_id"]?.normalizedUuid() ?: return null
            val rawRecipientDeviceId =
                data["recipient_device_id"]?.takeIf(String::isNotBlank)
            val recipientDeviceId = rawRecipientDeviceId?.normalizedUuid()
            if (rawRecipientDeviceId != null && recipientDeviceId == null) return null
            val callType = data["call_type"]?.takeIf {
                it == "VOICE"
            } ?: return null
            val expiresAt = data["expires_at"]?.toLongOrNull() ?: return null
            if (expiresAt <= now) return null

            return IncomingCallPush(
                callId = callId,
                senderIdentityId = senderIdentityId,
                recipientIdentityId = recipientIdentityId,
                recipientDeviceId = recipientDeviceId,
                callType = callType,
                expiresAt = expiresAt
            )
        }

        private fun String.normalizedUuid(): String? = try {
            UUID.fromString(this).toString()
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}
