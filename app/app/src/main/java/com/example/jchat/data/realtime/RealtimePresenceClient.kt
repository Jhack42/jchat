package com.example.jchat.data.realtime

import android.util.Log
import com.example.jchat.data.auth.JChatApi
import com.example.jchat.data.auth.ServerConfigStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.net.URI
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class RealtimePresenceClient {
    private val httpClient = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    suspend fun maintain(serverUrl: String, sessionToken: String) {
        var retryDelayMillis = INITIAL_RETRY_DELAY_MILLIS
        while (currentCoroutineContext().isActive) {
            try {
                val identity = JChatApi.currentIdentity(serverUrl, sessionToken)
                check(identity.configured) { "La cuenta no tiene una identidad Realtime vinculada." }
                val deviceId = identity.sessionDeviceId
                    ?: throw IllegalStateException("La sesión no está vinculada a un dispositivo autorizado.")
                val accessToken = JChatApi.realtimeAccessToken(serverUrl, sessionToken, deviceId)
                val connected = awaitSocket(serverUrl, accessToken)
                if (connected) retryDelayMillis = INITIAL_RETRY_DELAY_MILLIS
                delay(INITIAL_RETRY_DELAY_MILLIS)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (exception: Exception) {
                Log.w(TAG, "Realtime no está conectado; se volverá a intentar.", exception)
                delay(retryDelayMillis)
                retryDelayMillis = (retryDelayMillis * 2).coerceAtMost(MAX_RETRY_DELAY_MILLIS)
            }
        }
    }

    fun close() {
        httpClient.dispatcher.cancelAll()
        httpClient.connectionPool.evictAll()
        httpClient.dispatcher.executorService.shutdown()
    }

    private suspend fun awaitSocket(serverUrl: String, accessToken: String): Boolean {
        val terminated = CompletableDeferred<Unit>()
        val opened = AtomicBoolean(false)
        val request = Request.Builder()
            .url(webSocketUrl(serverUrl))
            .header("Authorization", "Bearer $accessToken")
            .header("Sec-WebSocket-Protocol", "jchat.v1")
            .build()
        val socket = httpClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                opened.set(true)
                Log.i(TAG, "Conexión Realtime establecida.")
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, reason)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                terminated.complete(Unit)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val status = response?.code?.let { " (HTTP $it)" }.orEmpty()
                terminated.completeExceptionally(
                    IllegalStateException("Falló la conexión WebSocket Realtime$status.", t)
                )
            }
        })

        return try {
            terminated.await()
            opened.get()
        } finally {
            socket.cancel()
        }
    }

    internal fun webSocketUrl(serverUrl: String): String {
        val base = URI(ServerConfigStore.normalizeServerUrl(serverUrl))
        val scheme = when (base.scheme.lowercase()) {
            "http" -> "ws"
            "https" -> "wss"
            else -> throw IllegalArgumentException("El servidor debe usar HTTP o HTTPS.")
        }
        return URI(scheme, base.rawAuthority, "/ws", null, null).toASCIIString()
    }

    private companion object {
        const val TAG = "JChatRealtime"
        const val INITIAL_RETRY_DELAY_MILLIS = 1_000L
        const val MAX_RETRY_DELAY_MILLIS = 30_000L
    }
}
