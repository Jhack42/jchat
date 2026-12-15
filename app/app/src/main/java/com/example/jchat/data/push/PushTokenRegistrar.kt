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
        if (!BuildConfig.FCM_ENABLED) return false
        return withContext(Dispatchers.IO) {
            try {
                val appContext = context.applicationContext
                val serverStore = ServerConfigStore(appContext)
                val tokenStore = SecureTokenStore(appContext)
                val serverUrl = serverStore.readUrl()
                val account = tokenStore.activeAccount(serverUrl) ?: return@withContext false
                val sessionToken = tokenStore.readToken(account) ?: return@withContext false
                val fcmToken = Tasks.await(FirebaseMessaging.getInstance().token)
                JChatApi.registerPushToken(serverUrl, sessionToken, fcmToken)
                true
            } catch (exception: Exception) {
                Log.w(TAG, "No se pudo registrar el token FCM.", exception)
                false
            }
        }
    }
}
