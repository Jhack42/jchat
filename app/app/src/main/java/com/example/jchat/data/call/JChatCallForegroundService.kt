package com.example.jchat.data.call

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.content.ContextCompat
import androidx.core.telecom.CallAttributesCompat
import androidx.core.telecom.CallControlResult
import androidx.core.telecom.CallControlScope
import androidx.core.telecom.CallEndpointCompat
import androidx.core.telecom.CallsManager
import com.example.jchat.JChatApplication
import com.example.jchat.MainActivity
import com.example.jchat.R
import com.example.jchat.core.navigation.AppViewModel
import com.example.jchat.data.push.CallNotificationPublisher
import com.example.jchat.data.push.NotificationDiagnosticStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

class JChatCallForegroundService : Service() {
    companion object {
        private const val CHANNEL_ID = "jchat_active_calls"
        private const val NOTIFICATION_ID = 8202
        internal const val ACTION_END_CALL = "com.example.jchat.action.END_CALL"
        private const val EXTRA_CALL_ID = "jchat.call.service.call_id"
        private const val TAG = "JChatCallService"
        private val MEDIA_CALL_STATUSES = setOf(
            CallUiStatus.CONNECTING,
            CallUiStatus.CONNECTED,
            CallUiStatus.RECONNECTING
        )

        internal fun start(
            context: Context,
            manager: CallManager,
            viewModel: AppViewModel,
            accountId: String?
        ) {
            val application = context.applicationContext as JChatApplication
            application.retainCallSession(manager, viewModel, accountId)
            val intent = Intent(context, JChatCallForegroundService::class.java)
                .putExtra(EXTRA_CALL_ID, manager.state.value?.callId)
            try {
                ContextCompat.startForegroundService(application, intent)
            } catch (exception: RuntimeException) {
                application.releaseCallManager(manager)
                manager.recordClientDiagnostic(
                    "call_service_start_failed",
                    exception.javaClass.simpleName
                )
                NotificationDiagnosticStore.record(
                    context,
                    "CALL_FOREGROUND_SERVICE",
                    "BLOCKED",
                    "Android no permitió iniciar el servicio de llamada: " +
                        exception.javaClass.simpleName
                )
                Log.w(TAG, "Android bloqueó el inicio del servicio de llamada.", exception)
            }
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var callManager: CallManager? = null
    private var callControlScope: CallControlScope? = null
    private var callStateJob: Job? = null
    private var telecomCallJob: Job? = null
    private var availableEndpoints = emptyList<CallEndpointCompat>()
    private var registeredCallId: String? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val application = application as JChatApplication
        callManager = application.activeCallManager
        val manager = callManager
        val state = manager?.state?.value
        if (manager == null || state == null) {
            stopSelf(startId)
            return START_NOT_STICKY
        }

        if (intent?.action == ACTION_END_CALL) {
            if (intent.getStringExtra(EXTRA_CALL_ID) == state.callId) {
                if (state.status == CallUiStatus.INCOMING_RINGING) {
                    manager.rejectIncoming()
                } else {
                    manager.endCall()
                }
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf(startId)
            }
            return START_NOT_STICKY
        }

        startCallForeground(state)
        if (registeredCallId != state.callId) {
            registeredCallId = state.callId
            observeCallState(manager, state.callId)
            registerWithTelecom(manager, state)
        }
        return START_NOT_STICKY
    }

    private fun observeCallState(manager: CallManager, callId: String) {
        callStateJob?.cancel()
        callStateJob = serviceScope.launch {
            manager.state.collect { state ->
                if (state?.callId != callId) return@collect
                if (state.status in setOf(
                        CallUiStatus.ENDED,
                        CallUiStatus.END_CONFIRMATION_FAILED,
                        CallUiStatus.FAILED
                    )
                ) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                } else {
                    try {
                        startCallForeground(state)
                    } catch (exception: RuntimeException) {
                        manager.recordClientDiagnostic(
                            "call_foreground_update_failed",
                            exception.javaClass.simpleName
                        )
                        NotificationDiagnosticStore.record(
                            this@JChatCallForegroundService,
                            "CALL_FOREGROUND_SERVICE",
                            "ERROR",
                            "No se pudo actualizar el servicio de llamada: " +
                                exception.javaClass.simpleName
                        )
                        Log.e(TAG, "No se pudo actualizar el servicio de llamada.", exception)
                        if (state.status in MEDIA_CALL_STATUSES) {
                            manager.endCall()
                        }
                    }
                }
                val control = callControlScope
                when (state.status) {
                    CallUiStatus.CONNECTED -> {
                        if (control != null) {
                            when (val result = control.setActive()) {
                                is CallControlResult.Success -> Unit
                                is CallControlResult.Error -> recordTelecomError(
                                    manager,
                                    "set_active",
                                    result
                                )
                            }
                        }
                    }
                    CallUiStatus.ENDED,
                    CallUiStatus.END_CONFIRMATION_FAILED,
                    CallUiStatus.FAILED -> {
                        if (control != null) {
                            when (val result = control.disconnect(
                                android.telecom.DisconnectCause(
                                    android.telecom.DisconnectCause.LOCAL
                                )
                            )) {
                                is CallControlResult.Success -> Unit
                                is CallControlResult.Error -> recordTelecomError(
                                    manager,
                                    "disconnect",
                                    result
                                )
                            }
                        }
                        stopSelf()
                    }
                    else -> Unit
                }
            }
        }
    }

    private fun registerWithTelecom(manager: CallManager, state: CallUiState) {
        telecomCallJob?.cancel()
        telecomCallJob = serviceScope.launch {
            try {
                val callsManager = CallsManager(this@JChatCallForegroundService)
                callsManager.registerAppWithTelecom(CallsManager.CAPABILITY_BASELINE)
                callsManager.addCall(
                    CallAttributesCompat(
                        displayName = "JChat",
                        address = Uri.parse("jchat:${state.callId}"),
                        direction = if (state.isIncoming) {
                            CallAttributesCompat.DIRECTION_INCOMING
                        } else {
                            CallAttributesCompat.DIRECTION_OUTGOING
                        },
                        callType = CallAttributesCompat.CALL_TYPE_AUDIO_CALL,
                        callCapabilities = 0,
                        preferredStartingCallEndpoint = null
                    ),
                    onAnswer = { callType ->
                        if (callType == CallAttributesCompat.CALL_TYPE_AUDIO_CALL) {
                            val control = callControlScope
                            if (control == null) {
                                manager.recordClientDiagnostic(
                                    "telecom_answer_failed",
                                    "Call control was not ready."
                                )
                            } else {
                                when (val result = control.answer(callType)) {
                                    is CallControlResult.Success -> manager.acceptIncoming()
                                    is CallControlResult.Error -> recordTelecomError(
                                        manager,
                                        "answer",
                                        result
                                    )
                                }
                            }
                        } else {
                            manager.recordClientDiagnostic(
                                "telecom_answer_rejected",
                                "Unsupported call type requested by Telecom."
                            )
                        }
                    },
                    onDisconnect = { manager.endCall() },
                    onSetActive = {
                        if (manager.state.value?.status == CallUiStatus.INCOMING_RINGING) {
                            manager.acceptIncoming()
                        }
                    },
                    onSetInactive = {
                        manager.recordClientDiagnostic(
                            "telecom_inactive_request",
                            "JChat ended the call because hold is not supported."
                        )
                        manager.endCall()
                    }
                ) {
                    callControlScope = this
                    launch {
                        var routeHandlerInstalled = false
                        this@addCall.availableEndpoints.collect { endpoints ->
                            this@JChatCallForegroundService.availableEndpoints = endpoints
                            if (!routeHandlerInstalled) {
                                routeHandlerInstalled = true
                                manager.setTelecomSpeakerRouteHandler(::requestSpeakerRoute)
                            }
                        }
                    }
                    launch {
                        currentCallEndpoint.collect { endpoint ->
                            manager.updateTelecomSpeakerRoute(
                                endpoint.type == CallEndpointCompat.TYPE_SPEAKER
                            )
                        }
                    }
                    when (manager.state.value?.status) {
                        CallUiStatus.CONNECTED -> {
                            launch {
                                when (val result = setActive()) {
                                    is CallControlResult.Success -> Unit
                                    is CallControlResult.Error -> recordTelecomError(
                                        manager,
                                        "set_active",
                                        result
                                    )
                                }
                            }
                        }
                        CallUiStatus.ENDED,
                        CallUiStatus.END_CONFIRMATION_FAILED,
                        CallUiStatus.FAILED -> {
                            launch {
                                when (val result = disconnect(
                                    android.telecom.DisconnectCause(
                                        android.telecom.DisconnectCause.LOCAL
                                    )
                                )) {
                                    is CallControlResult.Success -> Unit
                                    is CallControlResult.Error -> recordTelecomError(
                                        manager,
                                        "disconnect",
                                        result
                                    )
                                }
                            }
                        }
                        else -> Unit
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (exception: Exception) {
                manager.recordClientDiagnostic(
                    "telecom_registration_failed",
                    "${exception.javaClass.simpleName}: ${exception.message ?: "no detail"}"
                )
                NotificationDiagnosticStore.record(
                    this@JChatCallForegroundService,
                    "CORE_TELECOM",
                    "ERROR",
                    "No se pudo registrar la llamada: ${exception.javaClass.simpleName}."
                )
                Log.e(TAG, "No se pudo registrar la llamada en Core-Telecom.", exception)
            }
        }
    }

    private fun requestSpeakerRoute(useSpeaker: Boolean) {
        val manager = callManager ?: return
        val endpointType = if (useSpeaker) {
            CallEndpointCompat.TYPE_SPEAKER
        } else {
            CallEndpointCompat.TYPE_EARPIECE
        }
        val endpoint = availableEndpoints.firstOrNull { it.type == endpointType }
        if (endpoint == null) {
            manager.recordClientDiagnostic(
                "telecom_audio_route_unavailable",
                "endpointType=$endpointType"
            )
            return
        }
        val control = callControlScope ?: return
        serviceScope.launch {
            when (val result = control.requestEndpointChange(endpoint)) {
                is CallControlResult.Success -> Unit
                is CallControlResult.Error -> recordTelecomError(
                    manager,
                    "request_endpoint_change",
                    result
                )
            }
        }
    }

    private fun recordTelecomError(
        manager: CallManager,
        operation: String,
        result: CallControlResult.Error
    ) {
        val detail = result.toString()
        manager.recordClientDiagnostic("telecom_$operation", detail)
        NotificationDiagnosticStore.record(
            this,
            "CORE_TELECOM",
            "ERROR",
            "Falló $operation en Core-Telecom."
        )
        Log.w(TAG, "Falló $operation en Core-Telecom: $detail")
    }

    private fun startCallForeground(state: CallUiState) {
        val notification = buildNotification(state)
        val microphoneGranted = state.status in MEDIA_CALL_STATUSES &&
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
        when {
            Build.VERSION.SDK_INT >= 34 -> {
                val serviceType = ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL or
                    if (microphoneGranted) {
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                    } else {
                        0
                    }
                startForeground(NOTIFICATION_ID, notification, serviceType)
            }
            Build.VERSION.SDK_INT >= 30 && microphoneGranted ->
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                )
            else -> startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(state: CallUiState): Notification {
        val isWaiting = state.status in setOf(
            CallUiStatus.INCOMING_RINGING,
            CallUiStatus.CALLING,
            CallUiStatus.RINGING
        )
        val isTerminating = state.status == CallUiStatus.ENDING
        val person = Person.Builder()
            .setName("Llamada de JChat")
            .setImportant(true)
            .build()
        val endIntent = PendingIntent.getService(
            this,
            state.callId.hashCode(),
            Intent(this, JChatCallForegroundService::class.java)
                .setAction(ACTION_END_CALL)
                .putExtra(EXTRA_CALL_ID, state.callId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val openIntent = PendingIntent.getActivity(
            this,
            state.callId.hashCode(),
            Intent(this, MainActivity::class.java)
                .putExtra(CallNotificationPublisher.EXTRA_CALL_ID, state.callId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_jchat)
            .setContentTitle("Llamada de JChat")
            .setContentText(state.message)
            .setCategory(
                if (isWaiting || isTerminating) {
                    NotificationCompat.CATEGORY_SERVICE
                } else {
                    NotificationCompat.CATEGORY_CALL
                }
            )
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .apply {
                if (isWaiting) {
                    addAction(
                        NotificationCompat.Action.Builder(
                            android.R.drawable.ic_menu_close_clear_cancel,
                            if (state.isIncoming) "Rechazar" else "Cancelar",
                            endIntent
                        ).build()
                    )
                } else if (!isTerminating) {
                    setStyle(NotificationCompat.CallStyle.forOngoingCall(person, endIntent))
                }
            }
            .build()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                "Llamadas activas",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Estado y controles de las llamadas activas de JChat"
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
            }
        )
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        callStateJob?.cancel()
        telecomCallJob?.cancel()
        serviceScope.cancel()
        callManager?.setTelecomSpeakerRouteHandler(null)
        val manager = callManager
        if (manager != null) {
            val shouldCloseManager =
                (application as JChatApplication).releaseCallManager(manager)
            if (shouldCloseManager) manager.close()
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}
