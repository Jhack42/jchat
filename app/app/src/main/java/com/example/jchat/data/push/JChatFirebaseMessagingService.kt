package com.example.jchat.data.push

import android.util.Log
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.example.jchat.JChatApplication
import com.example.jchat.data.realtime.JChatRealtimeService
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class JChatFirebaseMessagingService : FirebaseMessagingService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onNewToken(token: String) {
        NotificationDiagnosticStore.record(
            applicationContext,
            "FCM_TOKEN",
            "RECEIVED",
            "Firebase entregó o renovó el token del dispositivo."
        )
        scope.launch {
            try {
                val serverStore = com.example.jchat.data.auth.ServerConfigStore(applicationContext)
                val tokenStore = com.example.jchat.data.auth.SecureTokenStore(applicationContext)
                val serverUrl = serverStore.readUrl()
                val account = tokenStore.activeAccount(serverUrl)
                if (account == null) {
                    NotificationDiagnosticStore.record(
                        applicationContext,
                        "TOKEN_REGISTRATION",
                        "SKIPPED",
                        "No hay una cuenta activa cuando Firebase renueva el token."
                    )
                    return@launch
                }
                val sessionToken = tokenStore.readToken(account)
                if (sessionToken == null) {
                    NotificationDiagnosticStore.record(
                        applicationContext,
                        "TOKEN_REGISTRATION",
                        "SKIPPED",
                        "La cuenta activa no tiene una sesión válida."
                    )
                    return@launch
                }
                com.example.jchat.data.auth.JChatApi.registerPushToken(
                    serverUrl,
                    sessionToken,
                    token
                )
                NotificationDiagnosticStore.record(
                    applicationContext,
                    "TOKEN_REGISTRATION",
                    "OK",
                    "El token renovado se registró en el servidor."
                )
            } catch (exception: Exception) {
                NotificationDiagnosticStore.record(
                    applicationContext,
                    "TOKEN_REGISTRATION",
                    "ERROR",
                    "Falló el registro del token renovado: ${exception.javaClass.simpleName}."
                )
                Log.w(TAG, "No se pudo actualizar el token FCM.", exception)
            }
        }
    }

    override fun onMessageReceived(message: RemoteMessage) {
        val kind = message.data["kind"]
        when (kind) {
            "call_invite" -> {
                handleIncomingCall(message)
                return
            }
            "message_pending" -> handlePendingMessages(message)
            else -> {
                NotificationDiagnosticStore.record(
                    applicationContext,
                    "FCM_RECEIVE",
                    "IGNORED",
                    "Llegó un mensaje FCM de tipo no reconocido."
                )
                return
            }
        }
    }

    private fun handleIncomingCall(message: RemoteMessage) {
        val call = IncomingCallPush.parse(message.data, System.currentTimeMillis())
        if (call == null) {
            NotificationDiagnosticStore.record(
                applicationContext,
                "CALL_FCM_RECEIVE",
                "REJECTED",
                "La invitación FCM de llamada era inválida o ya había expirado."
            )
            return
        }

        val application = applicationContext as JChatApplication
        if (application.isForeground) {
            NotificationDiagnosticStore.record(
                applicationContext,
                "CALL_NOTIFICATION",
                "SKIPPED",
                "JChat está visible; el timbrado lo gestiona la llamada en primer plano."
            )
        } else if (application.wasIncomingCallResolved(call.callId)) {
            NotificationDiagnosticStore.record(
                applicationContext,
                "CALL_NOTIFICATION",
                "SKIPPED",
                "Se ignoró un push retrasado de una llamada ya resuelta."
            )
        } else {
            try {
                CallNotificationPublisher.showIncoming(applicationContext, call)
                if (application.wasIncomingCallResolved(call.callId)) {
                    CallNotificationPublisher.cancel(applicationContext, call.callId)
                    NotificationDiagnosticStore.record(
                        applicationContext,
                        "CALL_NOTIFICATION",
                        "SKIPPED",
                        "Se canceló un push retrasado de una llamada ya resuelta."
                    )
                } else {
                    NotificationDiagnosticStore.record(
                        applicationContext,
                        "CALL_NOTIFICATION",
                        "PUBLISHED",
                        "Se publicó una notificación de llamada entrante."
                    )
                }
            } catch (exception: Exception) {
                NotificationDiagnosticStore.record(
                    applicationContext,
                    "CALL_NOTIFICATION",
                    "ERROR",
                    "No se pudo publicar la llamada: ${exception.javaClass.simpleName}."
                )
                Log.e(TAG, "No se pudo publicar la notificación de llamada.", exception)
            }
        }

        if (
            application.isForeground ||
            JChatRealtimeService.isConnectionOwnerActive ||
            message.priority != RemoteMessage.PRIORITY_HIGH
        ) {
            return
        }
        try {
            JChatRealtimeService.start(applicationContext)
            NotificationDiagnosticStore.record(
                applicationContext,
                "CALL_REALTIME_RECOVERY",
                "STARTED",
                "Se inició la conexión Realtime para resolver la invitación temporal."
            )
        } catch (exception: RuntimeException) {
            NotificationDiagnosticStore.record(
                applicationContext,
                "CALL_REALTIME_RECOVERY",
                "BLOCKED",
                "Android no permitió iniciar Realtime: ${exception.javaClass.simpleName}."
            )
            Log.w(TAG, "No se pudo iniciar Realtime para resolver la llamada.", exception)
        }
    }

    private fun handlePendingMessages(message: RemoteMessage) {
        val messageId = message.data["message_id"]
        val conversationId = message.data["conversation_id"]
        Log.i(TAG, "ANDROID_FCM_RECEIVED message_id_present=${!messageId.isNullOrBlank()}")
        NotificationDiagnosticStore.record(
            applicationContext,
            "FCM_RECEIVE",
            "OK",
            "Llegó message_pending; message_id_present=${!messageId.isNullOrBlank()}, " +
                "conversation_id_present=${!conversationId.isNullOrBlank()}."
        )
        try {
            if ((applicationContext as JChatApplication).isForeground) {
                NotificationDiagnosticStore.record(
                    applicationContext,
                    "NOTIFICATION_PUBLISH",
                    "SKIPPED",
                    "FCM llegó mientras JChat estaba visible."
                )
            } else {
                val serverUrl =
                    com.example.jchat.data.auth.ServerConfigStore(applicationContext).readUrl()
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
        } catch (exception: Exception) {
            NotificationDiagnosticStore.record(
                applicationContext,
                "NOTIFICATION_PREPARE",
                "ERROR",
                "Falló la preparación inmediata: ${exception.javaClass.simpleName}."
            )
            Log.e(TAG, "No se pudo preparar la notificación FCM.", exception)
        }
        Log.i(TAG, "ANDROID_MESSAGE_SYNC_STARTED")
        if (JChatRealtimeService.isConnectionOwnerActive) return
        try {
            JChatRealtimeService.start(applicationContext)
        } catch (exception: RuntimeException) {
            NotificationDiagnosticStore.record(
                applicationContext,
                "REALTIME_SERVICE",
                "START_BLOCKED",
                "Android no permitió iniciar el servicio: ${exception.javaClass.simpleName}."
            )
            Log.w(TAG, "No se pudo iniciar el servicio Realtime desde FCM.", exception)
            scheduleRecovery()
        }
    }

    private fun scheduleRecovery() {
        val request = OneTimeWorkRequestBuilder<RealtimeRecoveryWorker>()
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .build()
        try {
            WorkManager.getInstance(applicationContext).enqueueUniqueWork(
                RECOVERY_WORK_NAME,
                ExistingWorkPolicy.KEEP,
                request
            )
            NotificationDiagnosticStore.record(
                applicationContext,
                "MESSAGE_RECOVERY",
                "SCHEDULED",
                "WorkManager aceptó la solicitud de recuperar mensajes pendientes."
            )
        } catch (exception: RuntimeException) {
            NotificationDiagnosticStore.record(
                applicationContext,
                "MESSAGE_RECOVERY",
                "ERROR",
                "No se pudo programar la recuperación: ${exception.javaClass.simpleName}."
            )
            throw exception
        }
    }

    private companion object {
        const val TAG = "JChatPush"
        const val RECOVERY_WORK_NAME = "jchat-realtime-recovery"
    }
}
