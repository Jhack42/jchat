package com.example.jchat.data.push

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.jchat.JChatApplication
import com.example.jchat.data.auth.JChatApi
import com.example.jchat.data.auth.SecureTokenStore
import com.example.jchat.data.auth.ServerConfigStore
import com.example.jchat.data.realtime.RealtimeInboundEvent
import com.example.jchat.data.realtime.JChatRealtimeService
import com.example.jchat.data.realtime.RealtimeDeliveryReceiver
import kotlinx.coroutines.CancellationException

class RealtimeRecoveryWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        if (JChatRealtimeService.isConnectionOwnerActive) {
            return Result.success()
        }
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
        val application = appContext as JChatApplication
        val client = application.realtimePresenceClient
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
            val store = application.localChatStore
            val recovered = client.recoverOnce(serverUrl, accessToken) { event ->
                if (event is RealtimeInboundEvent.Delivery) {
                    RealtimeDeliveryReceiver.receive(
                        appContext,
                        store,
                        account.id,
                        serverUrl,
                        event,
                        client
                    )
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
            } else if (JChatRealtimeService.isConnectionOwnerActive) {
                NotificationDiagnosticStore.record(
                    appContext,
                    "MESSAGE_RECOVERY",
                    "SKIPPED",
                    "El servicio Realtime tomó la conexión persistente."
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
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (exception: Exception) {
            NotificationDiagnosticStore.record(
                appContext,
                "MESSAGE_RECOVERY",
                "ERROR",
                "Falló la recuperación: ${exception.javaClass.simpleName}."
            )
            Log.w(TAG, "No se pudo recuperar mensajes pendientes.", exception)
            Result.retry()
        }
    }

    private companion object {
        const val TAG = "JChatPushRecovery"
    }
}
