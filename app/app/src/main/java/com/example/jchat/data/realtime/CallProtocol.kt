package com.example.jchat.data.realtime

import org.json.JSONObject

const val CALL_PROTOCOL_VERSION = 1

enum class CallKind(val wireValue: String) {
    VOICE("VOICE"),
    VIDEO("VIDEO");

    companion object {
        fun fromWire(value: String): CallKind =
            entries.firstOrNull { it.wireValue == value }
                ?: throw IllegalArgumentException("Tipo de llamada no válido.")
    }
}

enum class CallEventType(
    val wireValue: String,
    val clientSendable: Boolean = true
) {
    INVITE("call_invite"),
    RINGING("call_ringing"),
    ACCEPT("call_accept"),
    REJECT("call_reject"),
    BUSY("call_busy"),
    OFFER("call_offer"),
    ANSWER("call_answer"),
    ICE_CANDIDATE("ice_candidate"),
    END("call_end"),
    CANCEL("call_cancel"),
    TERMINATION_ACK("call_termination_ack"),
    TIMEOUT("call_timeout"),
    HEARTBEAT("call_heartbeat"),
    CONNECTED("call_connected"),
    INVITATION_CANCELLED("call_invitation_cancelled", clientSendable = false);

    companion object {
        fun fromWire(value: String): CallEventType =
            entries.firstOrNull { it.wireValue == value }
                ?: throw IllegalArgumentException("Evento de llamada no válido.")
    }
}

data class CallSignal(
    val type: CallEventType,
    val protocolVersion: Int,
    val callId: String,
    val eventId: String,
    val senderIdentityId: String,
    val senderDeviceId: String,
    val recipientIdentityId: String,
    val recipientDeviceId: String?,
    val kind: CallKind,
    val createdAt: Long,
    val expiresAt: Long,
    val payload: JSONObject?
)
