package com.example.jchat.data.realtime

import android.content.Context
import android.util.Log
import com.example.jchat.data.local.ChatMessagePayload
import com.example.jchat.data.local.SqlCipherChatStore
import com.example.jchat.data.push.ChatNotificationPublisher
import com.example.jchat.data.push.NotificationDiagnosticStore
import java.util.Base64

object RealtimeDeliveryReceiver {
    fun receive(
        context: Context,
        store: SqlCipherChatStore,
        accountId: String,
        serverOrigin: String,
        event: RealtimeInboundEvent.Delivery,
        client: RealtimePresenceClient
    ) {
        val conversation = store.conversationForPeerIdentity(accountId, event.senderIdentityId)
        if (conversation == null) {
            NotificationDiagnosticStore.record(
                context,
                "MESSAGE_RECOVERY",
                "BLOCKED",
                "No se encontró una conversación local para la identidad remitente."
            )
            return
        }
        val payload = try {
            Base64.getUrlDecoder().decode(event.encryptedPayload)
        } catch (exception: IllegalArgumentException) {
            NotificationDiagnosticStore.record(
                context,
                "MESSAGE_RECOVERY",
                "ERROR",
                "El payload recuperado no es Base64URL válido."
            )
            return
        }
        val now = System.currentTimeMillis()
        val inserted = store.saveMessage(
            messageId = event.messageId,
            operationId = event.operationId,
            conversationId = conversation.id,
            senderIdentityRef = event.senderIdentityId,
            senderDeviceId = event.senderDeviceId,
            createdAt = event.clientCreatedAt ?: now,
            plaintext = ChatMessagePayload.displayText(payload),
            encryptedEnvelope = payload,
            deliveryState = "DELIVERED",
            isMine = false,
            clientCreatedAt = event.clientCreatedAt ?: now,
            senderSequence = event.senderSequence,
            acceptedAt = event.acceptedAt,
            deliveredAt = now
        )
        NotificationDiagnosticStore.record(
            context,
            "MESSAGE_STORAGE",
            if (inserted) "STORED" else "DUPLICATE",
            if (inserted) {
                "El mensaje se guardó localmente."
            } else {
                "El mensaje ya existía localmente y no se insertó de nuevo."
            }
        )
        Log.i(TAG, "ANDROID_MESSAGE_STORED inserted=$inserted")
        val acknowledged = client.acknowledge(
            event.messageId,
            event.senderIdentityId,
            event.senderDeviceId,
            event.operationId
        )
        NotificationDiagnosticStore.record(
            context,
            "MESSAGE_ACKNOWLEDGMENT",
            if (acknowledged) "SENT" else "FAILED",
            if (acknowledged) {
                "El ACK de recepción se envió por Realtime."
            } else {
                "No se pudo enviar el ACK de recepción por Realtime."
            }
        )
        Log.i(TAG, "ANDROID_MESSAGE_ACKNOWLEDGED sent=$acknowledged")
        if (inserted) {
            ChatNotificationPublisher.showRecovered(
                context,
                store,
                serverOrigin,
                accountId,
                conversation.id
            )
            Log.i(TAG, "ANDROID_NOTIFICATION_PUBLISH_ATTEMPTED")
        }
    }

    private const val TAG = "JChatDeliveryReceiver"
}
