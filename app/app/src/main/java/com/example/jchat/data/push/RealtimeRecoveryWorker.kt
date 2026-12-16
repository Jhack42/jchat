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
        val serverStore = ServerConfigStore(appContext)
        val tokenStore = SecureTokenStore(appContext)
        val serverUrl = serverStore.readUrl()
        val account = tokenStore.activeAccount(serverUrl) ?: return Result.success()
        val sessionToken = tokenStore.readToken(account) ?: return Result.success()
        val client = RealtimePresenceClient()
        return try {
            val identity = JChatApi.currentIdentity(serverUrl, sessionToken)
            val deviceId = identity.sessionDeviceId
                ?: return Result.retry()
            val accessToken = JChatApi.realtimeAccessToken(serverUrl, sessionToken, deviceId)
            val store = (appContext as JChatApplication).localChatStore
            val recovered = client.recoverOnce(serverUrl, accessToken) { event ->
                if (event is RealtimeInboundEvent.Delivery) {
                    receiveDelivery(store, account.id, serverUrl, event, client)
                }
            }
            if (recovered) {
                Log.i(TAG, "ANDROID_MESSAGE_SYNC_COMPLETED")
                Result.success()
            } else {
                Result.retry()
            }
        } catch (exception: Exception) {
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
            ?: return
        val payload = try {
            Base64.getUrlDecoder().decode(event.encryptedPayload)
        } catch (_: Exception) {
            return
        }
        val plaintext = ChatMessagePayload.displayText(payload)
        val now = System.currentTimeMillis()
        val inserted = store.saveMessage(
            messageId = event.messageId,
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
        Log.i(TAG, "ANDROID_MESSAGE_STORED message_id_present=true")
        client.acknowledge(
            event.messageId,
            event.senderIdentityId,
            event.senderDeviceId
        )
        Log.i(TAG, "ANDROID_MESSAGE_ACKNOWLEDGED")
        if (inserted) {
            ChatNotificationPublisher.showRecovered(
                applicationContext,
                store,
                serverOrigin,
                accountId,
                conversation.id
            )
            Log.i(TAG, "ANDROID_NOTIFICATION_SHOWN")
        }
    }

    private companion object {
        const val TAG = "JChatPushRecovery"
    }
}
