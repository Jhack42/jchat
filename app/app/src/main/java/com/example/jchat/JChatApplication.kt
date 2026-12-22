package com.example.jchat

import android.app.Application
import android.app.Activity
import android.os.Bundle
import coil3.ImageLoader
import coil3.gif.AnimatedImageDecoder
import com.example.jchat.data.auth.RemoteIdentityStatus
import com.example.jchat.data.local.SqlCipherChatStore
import com.example.jchat.data.call.CallManager
import com.example.jchat.data.call.CallUiStatus
import com.example.jchat.data.media.AudioPlaybackManager
import com.example.jchat.data.push.CallNotificationPublisher
import com.example.jchat.data.push.NotificationDiagnosticStore
import com.example.jchat.data.update.UpdateCheckWorker
import com.example.jchat.core.navigation.AppViewModel
import com.example.jchat.data.realtime.CallEventType
import com.example.jchat.data.realtime.RealtimeConnectionState
import com.example.jchat.data.realtime.RealtimeInboundEvent
import com.example.jchat.data.realtime.RealtimePresenceClient
import org.json.JSONObject

class JChatApplication : Application() {
    private data class RealtimeCallbacks(
        val onEvent: (RealtimeInboundEvent) -> Unit,
        val onConnected: () -> Unit,
        val bindSession: suspend (RemoteIdentityStatus) -> String
    )

    private var startedActivities = 0
    private val realtimeCallbacksLock = Any()
    private val pendingCallEvents = mutableListOf<RealtimeInboundEvent.CallEvent>()
    private val pendingCallDeclines = LinkedHashMap<String, Long>()
    private val resolvedIncomingCalls = LinkedHashMap<String, Long>()
    private var deferredRealtimeCallbackClose: AutoCloseable? = null

    @Volatile
    private var realtimeCallbacks: RealtimeCallbacks? = null

    lateinit var localChatStore: SqlCipherChatStore
        private set
    val realtimePresenceClient = RealtimePresenceClient()
    @Volatile
    internal var activeCallManager: CallManager? = null
        private set
    @Volatile
    private var activeCallAccountId: String? = null
    @Volatile
    private var activeCallViewModel: AppViewModel? = null

    val gifImageLoader: ImageLoader by lazy {
        ImageLoader.Builder(this)
            .components { add(AnimatedImageDecoder.Factory()) }
            .build()
    }
    val audioPlaybackManager: AudioPlaybackManager by lazy {
        AudioPlaybackManager(this)
    }

    @Volatile
    var isForeground: Boolean = false
        private set

    fun registerRealtimeCallbacks(
        onEvent: (RealtimeInboundEvent) -> Unit,
        onConnected: () -> Unit,
        bindSession: suspend (RemoteIdentityStatus) -> String
    ): AutoCloseable {
        val callbacks = RealtimeCallbacks(onEvent, onConnected, bindSession)
        val queuedCallEvents: List<RealtimeInboundEvent.CallEvent>
        synchronized(realtimeCallbacksLock) {
            realtimeCallbacks = callbacks
            val now = System.currentTimeMillis()
            pendingCallEvents.removeAll { it.signal.expiresAt <= now }
            queuedCallEvents = pendingCallEvents.toList()
            pendingCallEvents.clear()
        }
        queuedCallEvents.forEach(::dispatchRealtimeEvent)
        return AutoCloseable {
            synchronized(realtimeCallbacksLock) {
                if (realtimeCallbacks === callbacks) {
                    realtimeCallbacks = null
                }
            }
        }
    }

    fun releaseRealtimeCallbacks(registration: AutoCloseable) {
        val closeNow = synchronized(realtimeCallbacksLock) {
            if (activeCallManager == null) {
                true
            } else {
                deferredRealtimeCallbackClose = registration
                false
            }
        }
        if (closeNow) registration.close()
    }

    internal fun callManagerForAccount(accountId: String?): CallManager? =
        synchronized(realtimeCallbacksLock) {
            if (accountId != null && activeCallAccountId == accountId) {
                activeCallManager
            } else {
                null
            }
        }

    internal fun retainCallSession(
        manager: CallManager,
        viewModel: AppViewModel,
        accountId: String?
    ) {
        synchronized(realtimeCallbacksLock) {
            activeCallManager = manager
            activeCallAccountId = accountId
            activeCallViewModel = viewModel
        }
        viewModel.retainCallSession()
    }

    internal fun releaseCallManager(manager: CallManager): Boolean {
        val (viewModel, callbackToClose, shouldCloseManager) =
            synchronized(realtimeCallbacksLock) {
            if (activeCallManager !== manager) return false
            activeCallManager = null
            activeCallAccountId = null
            val retainedViewModel = activeCallViewModel
            activeCallViewModel = null
            val closeManager = deferredRealtimeCallbackClose != null
            Triple(retainedViewModel, deferredRealtimeCallbackClose.also {
                deferredRealtimeCallbackClose = null
            }, closeManager)
        }
        viewModel?.releaseCallSession()
        callbackToClose?.close()
        return shouldCloseManager
    }

    internal fun endCallFromNotification(callId: String) {
        val manager = synchronized(realtimeCallbacksLock) { activeCallManager }
        val state = manager?.state?.value
        if (state?.callId == callId) {
            if (state.status == CallUiStatus.INCOMING_RINGING) {
                manager.rejectIncoming()
            } else {
                manager.endCall()
            }
            return
        }

        synchronized(realtimeCallbacksLock) {
            val now = System.currentTimeMillis()
            pendingCallDeclines.entries.removeAll {
                now - it.value > CALL_RESOLUTION_RETENTION_MILLIS
            }
            pendingCallDeclines[callId] = now
            while (pendingCallDeclines.size > MAX_RESOLVED_CALLS) {
                pendingCallDeclines.remove(pendingCallDeclines.keys.first())
            }
        }
        CallNotificationPublisher.cancel(this, callId)
    }

    fun dispatchRealtimeEvent(event: RealtimeInboundEvent): Boolean {
        val callSignal = (event as? RealtimeInboundEvent.CallEvent)?.signal
        if (callSignal?.type == CallEventType.INVITE) {
            val declineRequested = synchronized(realtimeCallbacksLock) {
                pendingCallDeclines.containsKey(callSignal.callId)
            }
            if (declineRequested) {
                val sent = realtimePresenceClient.sendCallResponse(
                    CallEventType.REJECT,
                    callSignal,
                    JSONObject().put("reason", "declined")
                )
                CallNotificationPublisher.cancel(this, callSignal.callId)
                if (sent) {
                    synchronized(realtimeCallbacksLock) {
                        pendingCallDeclines.remove(callSignal.callId)
                        rememberResolvedIncomingCall(callSignal.callId)
                    }
                } else {
                    NotificationDiagnosticStore.record(
                        this,
                        "CALL_NOTIFICATION",
                        "ERROR",
                        "No se pudo enviar el rechazo desde la pantalla bloqueada."
                    )
                }
                return true
            }
        }
        val resolvedCallId =
            callSignal?.takeIf { it.type in RESOLVED_CALL_EVENTS }?.callId
        val callbacks = synchronized(realtimeCallbacksLock) {
            val now = System.currentTimeMillis()
            resolvedIncomingCalls.entries.removeAll {
                now - it.value > CALL_RESOLUTION_RETENTION_MILLIS
            }
            pendingCallDeclines.entries.removeAll {
                now - it.value > CALL_RESOLUTION_RETENTION_MILLIS
            }
            if (resolvedCallId != null) {
                rememberResolvedIncomingCall(resolvedCallId)
            }
            if (
                callSignal?.type == CallEventType.INVITE &&
                resolvedIncomingCalls.containsKey(callSignal.callId)
            ) {
                return true
            }
            val registered = realtimeCallbacks
            if (registered == null && event is RealtimeInboundEvent.CallEvent) {
                pendingCallEvents.removeAll { it.signal.expiresAt <= now }
                if (event.signal.type == CallEventType.INVITE) {
                    pendingCallEvents.removeAll { it.signal.callId == event.signal.callId }
                    while (pendingCallEvents.count {
                            it.signal.type == CallEventType.INVITE
                        } >= MAX_PENDING_CALLS
                    ) {
                        val oldestInvite = pendingCallEvents.indexOfFirst {
                            it.signal.type == CallEventType.INVITE
                        }
                        if (oldestInvite < 0) break
                        val callId = pendingCallEvents[oldestInvite].signal.callId
                        pendingCallEvents.removeAll { it.signal.callId == callId }
                    }
                    pendingCallEvents.add(event)
                } else if (pendingCallEvents.any { it.signal.callId == event.signal.callId }) {
                    pendingCallEvents.add(event)
                    while (pendingCallEvents.size > MAX_PENDING_CALL_EVENTS) {
                        pendingCallEvents.removeAt(0)
                    }
                }
            }
            registered
        }
        if (resolvedCallId != null) {
            CallNotificationPublisher.cancel(this, resolvedCallId)
        }
        if (callbacks == null) {
            if (
                callSignal != null &&
                callSignal.type in setOf(CallEventType.END, CallEventType.CANCEL)
            ) {
                val sent = realtimePresenceClient.sendCallResponse(
                    CallEventType.TERMINATION_ACK,
                    callSignal
                )
                if (!sent) {
                    NotificationDiagnosticStore.record(
                        this,
                        "CALL_TERMINATION_ACK",
                        "ERROR",
                        "No se pudo confirmar al otro dispositivo que se detuvo el timbrado."
                    )
                }
            }
            return false
        }
        callbacks.onEvent(event)
        return true
    }

    internal fun wasIncomingCallResolved(callId: String): Boolean =
        synchronized(realtimeCallbacksLock) {
            val now = System.currentTimeMillis()
            resolvedIncomingCalls.entries.removeAll {
                now - it.value > CALL_RESOLUTION_RETENTION_MILLIS
            }
            pendingCallDeclines.entries.removeAll {
                now - it.value > CALL_RESOLUTION_RETENTION_MILLIS
            }
            resolvedIncomingCalls.containsKey(callId) ||
                pendingCallDeclines.containsKey(callId)
        }

    private fun rememberResolvedIncomingCall(callId: String) {
        resolvedIncomingCalls[callId] = System.currentTimeMillis()
        while (resolvedIncomingCalls.size > MAX_RESOLVED_CALLS) {
            resolvedIncomingCalls.remove(resolvedIncomingCalls.keys.first())
        }
    }

    fun notifyRealtimeConnected() {
        realtimeCallbacks?.onConnected?.invoke()
    }

    suspend fun bindRealtimeSession(identity: RemoteIdentityStatus): String =
        realtimeCallbacks?.bindSession?.invoke(identity).orEmpty()

    private companion object {
        const val MAX_PENDING_CALLS = 8
        const val MAX_PENDING_CALL_EVENTS = 64
        const val MAX_RESOLVED_CALLS = 128
        const val CALL_RESOLUTION_RETENTION_MILLIS = 60_000L
        val RESOLVED_CALL_EVENTS = setOf(
            CallEventType.ACCEPT,
            CallEventType.REJECT,
            CallEventType.BUSY,
            CallEventType.END,
            CallEventType.CANCEL,
            CallEventType.TERMINATION_ACK,
            CallEventType.TIMEOUT,
            CallEventType.INVITATION_CANCELLED
        )
    }

    override fun onCreate() {
        super.onCreate()
        UpdateCheckWorker.schedule(this)
        localChatStore = SqlCipherChatStore(this).also { it.open() }
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                val wasForeground = isForeground
                startedActivities++
                isForeground = startedActivities > 0
                if (
                    !wasForeground &&
                    isForeground &&
                    realtimePresenceClient.status.value.state == RealtimeConnectionState.CONNECTED
                ) {
                    notifyRealtimeConnected()
                }
            }

            override fun onActivityStopped(activity: Activity) {
                startedActivities = (startedActivities - 1).coerceAtLeast(0)
                isForeground = startedActivities > 0
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }
}
