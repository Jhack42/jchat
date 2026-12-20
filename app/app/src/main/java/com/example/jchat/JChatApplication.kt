package com.example.jchat

import android.app.Application
import android.app.Activity
import android.os.Bundle
import coil3.ImageLoader
import coil3.gif.AnimatedImageDecoder
import com.example.jchat.data.auth.RemoteIdentityStatus
import com.example.jchat.data.local.SqlCipherChatStore
import com.example.jchat.data.call.CallManager
import com.example.jchat.data.media.AudioPlaybackManager
import com.example.jchat.core.navigation.AppViewModel
import com.example.jchat.data.realtime.CallEventType
import com.example.jchat.data.realtime.RealtimeConnectionState
import com.example.jchat.data.realtime.RealtimeInboundEvent
import com.example.jchat.data.realtime.RealtimePresenceClient

class JChatApplication : Application() {
    private data class RealtimeCallbacks(
        val onEvent: (RealtimeInboundEvent) -> Unit,
        val onConnected: () -> Unit,
        val bindSession: suspend (RemoteIdentityStatus) -> String
    )

    private var startedActivities = 0
    private val realtimeCallbacksLock = Any()
    private val pendingCallEvents = mutableListOf<RealtimeInboundEvent.CallEvent>()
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
        queuedCallEvents.forEach(callbacks.onEvent)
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

    internal fun retainCallSession(manager: CallManager, viewModel: AppViewModel) {
        activeCallManager = manager
        activeCallViewModel = viewModel
        viewModel.retainCallSession()
    }

    internal fun releaseCallManager(manager: CallManager): Boolean {
        val (viewModel, callbackToClose, shouldCloseManager) =
            synchronized(realtimeCallbacksLock) {
            if (activeCallManager !== manager) return false
            activeCallManager = null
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

    fun dispatchRealtimeEvent(event: RealtimeInboundEvent): Boolean {
        val callbacks = synchronized(realtimeCallbacksLock) {
            val registered = realtimeCallbacks
            if (registered == null && event is RealtimeInboundEvent.CallEvent) {
                val now = System.currentTimeMillis()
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
        if (callbacks == null) return false
        callbacks.onEvent(event)
        return true
    }

    fun notifyRealtimeConnected() {
        realtimeCallbacks?.onConnected?.invoke()
    }

    suspend fun bindRealtimeSession(identity: RemoteIdentityStatus): String =
        realtimeCallbacks?.bindSession?.invoke(identity).orEmpty()

    private companion object {
        const val MAX_PENDING_CALLS = 8
        const val MAX_PENDING_CALL_EVENTS = 64
    }

    override fun onCreate() {
        super.onCreate()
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
