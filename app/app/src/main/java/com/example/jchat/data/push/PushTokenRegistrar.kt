package com.example.jchat.data.push

import android.content.Context
import android.util.Log
import com.example.jchat.BuildConfig
import com.example.jchat.data.auth.JChatApi
import com.example.jchat.data.auth.SecureTokenStore
import com.example.jchat.data.auth.ServerConfigStore
import com.google.android.gms.tasks.Tasks
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object PushTokenRegistrar {
    private const val TAG = "JChatPush"

    suspend fun registerCurrent(context: Context): Boolean {
        if (!BuildConfig.FCM_ENABLED) {
            NotificationDiagnosticStore.record(
                context,
                "FCM_CONFIGURATION",
                "BLOCKED",
                "Falta app/app/google-services.json; FCM no está habilitado."
            )
            Log.w(
                TAG,
                "FCM no está configurado; agrega app/app/google-services.json para habilitar push."
            )
            return false
        }
        return withContext(Dispatchers.IO) {
            try {
                val appContext = context.applicationContext
                val serverStore = ServerConfigStore(appContext)
                val tokenStore = SecureTokenStore(appContext)
                val serverUrl = serverStore.readUrl()
                val account = tokenStore.activeAccount(serverUrl)
                if (account == null) {
                    NotificationDiagnosticStore.record(
                        appContext,
                        "TOKEN_REGISTRATION",
                        "SKIPPED",
                        "No hay una cuenta activa para registrar el token FCM."
                    )
                    return@withContext false
                }
                val sessionToken = tokenStore.readToken(account)
                if (sessionToken == null) {
                    NotificationDiagnosticStore.record(
                        appContext,
                        "TOKEN_REGISTRATION",
                        "SKIPPED",
                        "La cuenta activa no tiene una sesión válida."
                    )
                    return@withContext false
                }
                val fcmToken = Tasks.await(FirebaseMessaging.getInstance().token)
                JChatApi.registerPushToken(serverUrl, sessionToken, fcmToken)
                NotificationDiagnosticStore.record(
                    appContext,
                    "TOKEN_REGISTRATION",
                    "OK",
                    "El token FCM se registró en el servidor."
                )
                true
            } catch (exception: Exception) {
                NotificationDiagnosticStore.record(
                    context,
                    "TOKEN_REGISTRATION",
                    "ERROR",
                    "Falló el registro FCM: ${exception.javaClass.simpleName}."
                )
                Log.w(TAG, "No se pudo registrar el token FCM.", exception)
                false
            }
        }
    }
}
