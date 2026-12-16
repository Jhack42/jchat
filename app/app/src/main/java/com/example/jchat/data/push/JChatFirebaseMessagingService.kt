package com.example.jchat.data.push

import android.util.Log
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.example.jchat.JChatApplication
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class JChatFirebaseMessagingService : FirebaseMessagingService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onNewToken(token: String) {
        scope.launch {
            try {
                val serverStore = com.example.jchat.data.auth.ServerConfigStore(applicationContext)
                val tokenStore = com.example.jchat.data.auth.SecureTokenStore(applicationContext)
                val serverUrl = serverStore.readUrl()
                val account = tokenStore.activeAccount(serverUrl) ?: return@launch
                val sessionToken = tokenStore.readToken(account) ?: return@launch
                com.example.jchat.data.auth.JChatApi.registerPushToken(
                    serverUrl,
                    sessionToken,
                    token
                )
            } catch (exception: Exception) {
                Log.w(TAG, "No se pudo actualizar el token FCM.", exception)
            }
        }
    }

    override fun onMessageReceived(message: RemoteMessage) {
        val kind = message.data["kind"]
        if (kind != "message_pending") return
        val messageId = message.data["message_id"]
        val conversationId = message.data["conversation_id"]
        Log.i(TAG, "ANDROID_FCM_RECEIVED message_id_present=${!messageId.isNullOrBlank()}")
        if (!(applicationContext as JChatApplication).isForeground) {
            val serverUrl = com.example.jchat.data.auth.ServerConfigStore(applicationContext).readUrl()
            val accountId = com.example.jchat.data.auth.SecureTokenStore(applicationContext)
                .activeAccount(serverUrl)?.id
            ChatNotificationPublisher.showPending(
                applicationContext,
                (applicationContext as JChatApplication).localChatStore,
                serverUrl,
                accountId,
                conversationId
            )
        }
        Log.i(TAG, "ANDROID_MESSAGE_SYNC_STARTED")
        scheduleRecovery()
    }

    private fun scheduleRecovery() {
        val request = OneTimeWorkRequestBuilder<RealtimeRecoveryWorker>()
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .build()
        WorkManager.getInstance(applicationContext).enqueueUniqueWork(
            RECOVERY_WORK_NAME,
            ExistingWorkPolicy.KEEP,
            request
        )
    }

    private companion object {
        const val TAG = "JChatPush"
        const val RECOVERY_WORK_NAME = "jchat-realtime-recovery"
    }
}
