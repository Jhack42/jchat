package com.example.jchat.data.push

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.jchat.JChatApplication
import com.example.jchat.data.auth.JChatApi
import com.example.jchat.data.auth.SecureTokenStore
import com.example.jchat.data.auth.ServerConfigStore
import com.example.jchat.data.local.SqlCipherChatStore
import com.example.jchat.data.local.ChatMessagePayload
import com.example.jchat.data.realtime.RealtimeInboundEvent
import com.example.jchat.data.realtime.RealtimePresenceClient
import java.util.Base64

class RealtimeRecoveryWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        Log.i(TAG, "ANDROID_MESSAGE_SYNC_STARTED")
        val appContext = applicationContext
        NotificationDiagnosticStore.record(
            appContext,
            "MESSAGE_RECOVERY",
            "STARTED",
            "WorkManager inició la recuperación de mensajes pendientes."
        )
        val serverStore = ServerConfigStore(appContext)
        val tokenStore = SecureTokenStore(appContext)
        val serverUrl = serverStore.readUrl()
        val account = tokenStore.activeAccount(serverUrl)
        if (account == null) {
            NotificationDiagnosticStore.record(
                appContext,
                "MESSAGE_RECOVERY",
                "BLOCKED",
                "No hay una cuenta activa para recuperar mensajes."
            )
            return Result.success()
        }
        val sessionToken = tokenStore.readToken(account)
        if (sessionToken == null) {
            NotificationDiagnosticStore.record(
                appContext,
                "MESSAGE_RECOVERY",
                "BLOCKED",
                "La cuenta activa no tiene una sesión válida."
            )
            return Result.success()
        }
        val client = RealtimePresenceClient()
        return try {
            val identity = JChatApi.currentIdentity(serverUrl, sessionToken)
            val deviceId = identity.sessionDeviceId
            if (deviceId == null) {
                NotificationDiagnosticStore.record(
                    appContext,
                    "MESSAGE_RECOVERY",
                    "RETRY",
                    "El servidor no devolvió el identificador de dispositivo de la sesión."
                )
                return Result.retry()
            }
            val accessToken = JChatApi.realtimeAccessToken(serverUrl, sessionToken, deviceId)
            val store = (appContext as JChatApplication).localChatStore
            val recovered = client.recoverOnce(serverUrl, accessToken) { event ->
                if (event is RealtimeInboundEvent.Delivery) {
                    receiveDelivery(store, account.id, serverUrl, event, client)
                }
            }
            if (recovered) {
                Log.i(TAG, "ANDROID_MESSAGE_SYNC_COMPLETED")
                NotificationDiagnosticStore.record(
                    appContext,
                    "MESSAGE_RECOVERY",
                    "COMPLETED",
                    "La sesión de recuperación terminó correctamente."
                )
                Result.success()
            } else {
                NotificationDiagnosticStore.record(
                    appContext,
                    "MESSAGE_RECOVERY",
                    "RETRY",
                    "La sesión de recuperación no terminó; WorkManager volverá a intentarlo."
                )
                Result.retry()
            }
        } catch (exception: Exception) {
            NotificationDiagnosticStore.record(
                appContext,
                "MESSAGE_RECOVERY",
                "ERROR",
                "Falló la recuperación: ${exception.javaClass.simpleName}."
            )
            Log.w(TAG, "No se pudo recuperar mensajes pendientes.", exception)
            Result.retry()
        } finally {
            client.close()
        }
    }

    private fun receiveDelivery(
        store: SqlCipherChatStore,
        accountId: String,
        serverOrigin: String,
        event: RealtimeInboundEvent.Delivery,
        client: RealtimePresenceClient
    ) {
        val conversation = store.conversationForPeerIdentity(accountId, event.senderIdentityId)
        if (conversation == null) {
            NotificationDiagnosticStore.record(
                applicationContext,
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
                applicationContext,
                "MESSAGE_RECOVERY",
                "ERROR",
                "El payload recuperado no es Base64URL válido."
            )
            return
        }
        val plaintext = ChatMessagePayload.displayText(payload)
        val now = System.currentTimeMillis()
        val inserted = store.saveMessage(
            messageId = event.messageId,
            operationId = event.operationId,
            conversationId = conversation.id,
            senderIdentityRef = event.senderIdentityId,
            senderDeviceId = event.senderDeviceId,
            createdAt = event.clientCreatedAt ?: now,
            plaintext = plaintext,
            encryptedEnvelope = payload,
            deliveryState = "DELIVERED",
            isMine = false,
            clientCreatedAt = event.clientCreatedAt ?: now,
            senderSequence = event.senderSequence,
            acceptedAt = event.acceptedAt,
            deliveredAt = now
        )
        NotificationDiagnosticStore.record(
            applicationContext,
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
            applicationContext,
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
                applicationContext,
                store,
                serverOrigin,
                accountId,
                conversation.id
            )
            Log.i(TAG, "ANDROID_NOTIFICATION_PUBLISH_ATTEMPTED")
        }
    }

    private companion object {
        const val TAG = "JChatPushRecovery"
    }
}
