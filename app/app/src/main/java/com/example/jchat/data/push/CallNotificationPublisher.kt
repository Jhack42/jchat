package com.example.jchat.data.push

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.content.ContextCompat
import com.example.jchat.MainActivity
import com.example.jchat.R
import com.example.jchat.data.call.CallEndActionReceiver

internal object CallNotificationPublisher {
    const val EXTRA_CALL_ID = "jchat.extra.call_id"
    const val EXTRA_CALL_ACTION = "jchat.extra.call_action"
    const val ACTION_ANSWER = "jchat.action.answer_call"
    const val ACTION_DECLINE = "jchat.action.decline_call"

    private const val CHANNEL_ID = "jchat_incoming_calls"

    fun showIncoming(context: Context, call: IncomingCallPush) {
        ensureChannel(context)
        val caller = Person.Builder()
            .setName("Llamada entrante")
            .setImportant(true)
            .build()
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_jchat)
            .setContentTitle("Llamada entrante")
            .setContentText("Toca para abrir JChat")
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setStyle(
                NotificationCompat.CallStyle.forIncomingCall(
                    caller,
                    actionIntent(context, call.callId, ACTION_DECLINE),
                    actionIntent(context, call.callId, ACTION_ANSWER)
                )
            )
            .setContentIntent(openCallIntent(context, call.callId))
            .setOngoing(true)
            .setTimeoutAfter((call.expiresAt - System.currentTimeMillis()).coerceAtLeast(0))
            .apply {
                if (canUseFullScreenIntent(context)) {
                    setFullScreenIntent(
                        openCallIntent(context, call.callId),
                        true
                    )
                }
            }
            .build()

        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            throw SecurityException("Android notification permission is not granted.")
        }
        val notificationManager = NotificationManagerCompat.from(context)
        if (!notificationManager.areNotificationsEnabled()) {
            throw IllegalStateException("Android notifications are disabled for JChat.")
        }
        try {
            notificationManager.notify(notificationId(call.callId), notification)
        } catch (exception: SecurityException) {
            throw IllegalStateException(
                "Android rejected the incoming call notification.",
                exception
            )
        }
    }

    fun cancel(context: Context, callId: String) {
        NotificationManagerCompat.from(context).cancel(notificationId(callId))
    }

    private fun actionIntent(context: Context, callId: String, action: String): PendingIntent {
        val requestCode = (notificationId(callId) * 31 + action.hashCode()) and 0x7fffffff
        if (action == ACTION_DECLINE) {
            return PendingIntent.getBroadcast(
                context,
                requestCode,
                Intent(context, CallEndActionReceiver::class.java)
                    .setAction(ACTION_DECLINE)
                    .putExtra(EXTRA_CALL_ID, callId),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
        val intent = Intent(context, MainActivity::class.java).apply {
            this.action = action
            putExtra(EXTRA_CALL_ID, callId)
            putExtra(EXTRA_CALL_ACTION, action)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        return PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun openCallIntent(context: Context, callId: String): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            putExtra(EXTRA_CALL_ID, callId)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        return PendingIntent.getActivity(
            context,
            notificationId(callId),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun notificationId(callId: String): Int =
        9_000 + (callId.hashCode() and 0x7fffffff) % 50_000

    private fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                "Llamadas entrantes",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Notificaciones de llamadas de voz entrantes"
                setShowBadge(false)
                lockscreenVisibility = android.app.Notification.VISIBILITY_PRIVATE
            }
        )
    }

    private fun canUseFullScreenIntent(context: Context): Boolean =
        Build.VERSION.SDK_INT < 34 ||
            context.getSystemService(NotificationManager::class.java)
                .canUseFullScreenIntent()
}
