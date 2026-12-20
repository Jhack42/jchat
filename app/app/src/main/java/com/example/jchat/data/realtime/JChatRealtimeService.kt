package com.example.jchat.data.realtime

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.example.jchat.JChatApplication
import com.example.jchat.MainActivity
import com.example.jchat.R
import com.example.jchat.data.auth.SecureTokenStore
import com.example.jchat.data.auth.ServerConfigStore
import com.example.jchat.data.push.NotificationDiagnosticStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

class JChatRealtimeService : Service() {
    companion object {
        private const val CHANNEL_ID = "jchat_realtime_connection"
        private const val NOTIFICATION_ID = 8201
        private const val EXTRA_SERVER_URL = "jchat.realtime.server_url"
        private const val EXTRA_ACCOUNT_ID = "jchat.realtime.account_id"
        private const val TAG = "JChatRealtimeService"

        @Volatile
        private var connectionOwnerRequested = false

        val isConnectionOwnerActive: Boolean
            get() = connectionOwnerRequested

        fun start(context: Context, serverUrl: String? = null, accountId: String? = null) {
            val intent = Intent(context, JChatRealtimeService::class.java).apply {
                serverUrl?.let { putExtra(EXTRA_SERVER_URL, it) }
                accountId?.let { putExtra(EXTRA_ACCOUNT_ID, it) }
            }
            connectionOwnerRequested = true
            try {
                context.startForegroundService(intent)
            } catch (exception: RuntimeException) {
                connectionOwnerRequested = false
                throw exception
            }
        }

        fun stop(context: Context) {
            connectionOwnerRequested = false
            context.stopService(Intent(context, JChatRealtimeService::class.java))
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var connectionJob: Job? = null
    private var notificationJob: Job? = null
    private var sessionKey: String? = null
    private var sessionToken: String? = null
    private var foregroundStarted = false

    override fun onCreate() {
        super.onCreate()
        connectionOwnerRequested = true
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIFICATION_ID, buildNotification("Conectando a JChat…"))
        foregroundStarted = true
        observeConnectionStatus()
        return if (startRealtimeSession(intent, startId)) START_STICKY else START_NOT_STICKY
    }

    private fun startRealtimeSession(intent: Intent?, startId: Int): Boolean {
        val serverConfigStore = ServerConfigStore(this)
        val tokenStore = SecureTokenStore(this)
        val requestedServerUrl = intent?.getStringExtra(EXTRA_SERVER_URL)
            ?: serverConfigStore.readUrl()
        val serverUrl = try {
            ServerConfigStore.normalizeServerUrl(requestedServerUrl)
        } catch (exception: IllegalArgumentException) {
            failToStart(startId, "La dirección del servidor guardada no es válida.", exception)
            return false
        }
        val requestedAccountId = intent?.getStringExtra(EXTRA_ACCOUNT_ID)
        val account = if (requestedAccountId == null) {
            tokenStore.activeAccount(serverUrl)
        } else {
            tokenStore.accounts(serverUrl).firstOrNull { it.id == requestedAccountId }
        }
        val token = if (requestedAccountId == null && account == null) {
            tokenStore.readToken(serverUrl)
        } else {
            account?.let(tokenStore::readToken)
        }
        if (token.isNullOrBlank()) {
            failToStart(startId, "No hay una sesión guardada para mantener Realtime.", null)
            return false
        }

        val currentSessionKey = "$serverUrl:${account?.id ?: "legacy"}"
        if (
            connectionJob?.isActive == true &&
            sessionKey == currentSessionKey &&
            sessionToken == token
        ) {
            return true
        }
        sessionKey = currentSessionKey
        sessionToken = token
        val previousConnectionJob = connectionJob
        val application = application as JChatApplication
        val localStore = application.localChatStore
        connectionJob = serviceScope.launch {
            previousConnectionJob?.cancelAndJoin()
            try {
                application.realtimePresenceClient.maintain(
                    serverUrl = serverUrl,
                    sessionToken = token,
                    onInboundEvent = { event ->
                        try {
                            if (
                                event is RealtimeInboundEvent.CallEvent ||
                                application.isForeground
                            ) {
                                if (application.dispatchRealtimeEvent(event)) {
                                    return@maintain
                                }
                            }
                            if (event is RealtimeInboundEvent.CallEvent) {
                                return@maintain
                            }
                            if (event is RealtimeInboundEvent.Delivery) {
                                RealtimeDeliveryReceiver.receive(
                                    this@JChatRealtimeService,
                                    localStore,
                                    account?.id ?: return@maintain,
                                    serverUrl,
                                    event,
                                    application.realtimePresenceClient
                                )
                            }
                        } catch (exception: Exception) {
                            NotificationDiagnosticStore.record(
                                this@JChatRealtimeService,
                                "REALTIME_BACKGROUND_EVENT",
                                "ERROR",
                                "No se pudo procesar un evento Realtime en segundo plano: " +
                                    exception.javaClass.simpleName
                            )
                            Log.e(TAG, "No se pudo procesar el evento Realtime.", exception)
                        }
                    },
                    onConnected = application::notifyRealtimeConnected,
                    bindSessionDevice = application::bindRealtimeSession
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (exception: Exception) {
                NotificationDiagnosticStore.record(
                    this@JChatRealtimeService,
                    "REALTIME_SERVICE",
                    "ERROR",
                    "Falló el ciclo de conexión: ${exception.javaClass.simpleName}."
                )
                Log.e(TAG, "Falló el servicio Realtime.", exception)
            }
        }
        return true
    }

    private fun observeConnectionStatus() {
        if (notificationJob?.isActive == true) return
        val client = (application as JChatApplication).realtimePresenceClient
        notificationJob = serviceScope.launch {
            client.status.collect { status ->
                val message = when (status.state) {
                    RealtimeConnectionState.CONNECTED -> "Conectado a Rust."
                    RealtimeConnectionState.CONNECTING -> "Conectando a Rust…"
                    RealtimeConnectionState.UNAVAILABLE -> "Sin conexión. Reintentando…"
                    RealtimeConnectionState.IDLE -> "Servicio activo. Esperando conexión…"
                }
                updateNotification(message)
            }
        }
    }

    private fun updateNotification(message: String) {
        if (!foregroundStarted) return
        startForeground(NOTIFICATION_ID, buildNotification(message))
    }

    private fun buildNotification(message: String): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_SINGLE_TOP
            ),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_jchat)
            .setContentTitle("JChat en segundo plano")
            .setContentText(message)
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun failToStart(startId: Int, message: String, exception: Exception?) {
        connectionOwnerRequested = false
        foregroundStarted = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        NotificationDiagnosticStore.record(
            this,
            "REALTIME_SERVICE",
            "BLOCKED",
            message
        )
        if (exception == null) {
            Log.w(TAG, message)
        } else {
            Log.e(TAG, message, exception)
        }
        stopSelf(startId)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        connectionOwnerRequested = false
        foregroundStarted = false
        connectionJob?.cancel()
        notificationJob?.cancel()
        serviceScope.cancel()
        (application as JChatApplication).realtimePresenceClient.close()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        if (manager?.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "Conexión de JChat",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Mantiene activa la conexión para mensajes"
                    setShowBadge(false)
                }
            )
        }
    }

}
