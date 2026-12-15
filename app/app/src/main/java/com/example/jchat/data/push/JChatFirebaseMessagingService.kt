package com.example.jchat.data.push

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.example.jchat.JChatApplication
import com.example.jchat.MainActivity
import com.example.jchat.R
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
            showNotification(messageId, conversationId)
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

    private fun showNotification(messageId: String?, conversationId: String?) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
            && ContextCompat.checkSelfPermission(
                this,
                android.Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        createChannel()
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_CONVERSATION_ID, conversationId)
            putExtra(EXTRA_MESSAGE_ID, messageId)
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            messageId?.hashCode() ?: 0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("JChat")
            .setContentText("Tienes un nuevo mensaje")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(this).notify(
            messageId?.hashCode() ?: NOTIFICATION_ID,
            notification
        )
        Log.i(TAG, "ANDROID_NOTIFICATION_SHOWN")
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Mensajes",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Avisos de mensajes nuevos"
        }
        getSystemService(Context.NOTIFICATION_SERVICE)
            ?.let { it as NotificationManager }
            ?.createNotificationChannel(channel)
    }

    private companion object {
        const val TAG = "JChatPush"
        const val CHANNEL_ID = "jchat_messages"
        const val RECOVERY_WORK_NAME = "jchat-realtime-recovery"
        const val NOTIFICATION_ID = 7301
        const val EXTRA_CONVERSATION_ID = "jchat.extra.conversation_id"
        const val EXTRA_MESSAGE_ID = "jchat.extra.message_id"
    }
}
