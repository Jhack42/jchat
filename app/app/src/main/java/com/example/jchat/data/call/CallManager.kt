package com.example.jchat.data.call

import android.Manifest
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.util.Log
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.example.jchat.data.push.CallNotificationPublisher
import com.example.jchat.data.realtime.CallEventType
import com.example.jchat.data.realtime.CallSignal
import com.example.jchat.data.realtime.RealtimeInboundEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.webrtc.IceCandidate
import org.webrtc.PeerConnection
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

internal enum class CallUiStatus {
    INCOMING_RINGING,
    CALLING,
    RINGING,
    CONNECTING,
    CONNECTED,
    RECONNECTING,
    ENDING,
    ENDED,
    END_CONFIRMATION_FAILED,
    FAILED
}

internal data class CallUiState(
    val callId: String,
    val peerIdentityId: String,
    val status: CallUiStatus,
    val isIncoming: Boolean,
    val message: String,
    val microphoneMuted: Boolean = false,
    val speakerEnabled: Boolean = false
)

internal class CallManager(
    context: Context,
    private val signaling: CallSignalingClient,
    private val onCallSessionStarting: (CallManager) -> Unit = {},
    private val onIncomingCallMissed: (CallSignal, String) -> Unit = { _, _ -> }
) : AutoCloseable, WebRtcClient.Listener {
    companion object {
        private const val HEARTBEAT_INTERVAL_MILLIS = 25_000L
        private const val RECOVERY_TIMEOUT_MILLIS = 30_000L
        private const val TERMINATION_ACK_TIMEOUT_MILLIS = 12_000L
        private const val TAG = "JChatCallManager"
    }

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow<CallUiState?>(null)
    val state: StateFlow<CallUiState?> = _state.asStateFlow()
    private val closed = AtomicBoolean(false)
    private val audioManager = appContext.getSystemService(AudioManager::class.java)
    private val connectivityManager =
        appContext.getSystemService(ConnectivityManager::class.java)
    private var webRtcClient: WebRtcClient? = null
    private var outgoingSignal: CallSignal? = null
    private var remoteSignal: CallSignal? = null
    private var incoming = false
    private var accepted = false
    private var startingCall = false
    private var acceptingCall = false
    private var remoteDescriptionSet = false
    private var connectionSignalSent = false
    private var microphoneMuted = false
    private var speakerEnabled = false
    private var telecomSpeakerRouteHandler: ((Boolean) -> Unit)? = null
    private var savedAudioMode: Int? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private var ringtone: Ringtone? = null
    private var heartbeatJob: Job? = null
    private var recoveryJob: Job? = null
    private var terminationAcknowledgementJob: Job? = null
    private var offlineRetryJob: Job? = null
    private var offlineRetryCount = 0
    private var restartingIce = false
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private val pendingRemoteCandidates = mutableListOf<IceCandidate>()
    private val diagnosticEvents = mutableListOf<String>()

    fun collectSignals(
        signals: SharedFlow<CallSignal>,
        errors: SharedFlow<RealtimeInboundEvent.Error>
    ) {
        scope.launch {
            signals.collect(::handleSignal)
        }
        scope.launch {
            errors.collect(::handleError)
        }
    }

    fun recordClientDiagnostic(event: String, detail: String) {
        recordDiagnostic(event, detail)
    }

    fun diagnosticReport(): String {
        val state = _state.value
        val formatter = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSZ", Locale.US)
        val events = synchronized(diagnosticEvents) { diagnosticEvents.joinToString("\n") }
        val microphonePermission = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        return buildString {
            appendLine("JChat call diagnostic")
            appendLine("generatedAt=${formatter.format(Date())}")
            appendLine("callId=${state?.callId ?: "(none)"}")
            appendLine("status=${state?.status?.name ?: "(none)"}")
            appendLine("isIncoming=${state?.isIncoming ?: incoming}")
            appendLine("message=${state?.message ?: "(none)"}")
            appendLine("peerIdentityId=${state?.peerIdentityId ?: "(none)"}")
            appendLine("microphoneMuted=$microphoneMuted")
            appendLine("speakerEnabled=$speakerEnabled")
            appendLine("offlineRetryCount=$offlineRetryCount")
            appendLine("offlineRetryActive=${offlineRetryJob?.isActive == true}")
            appendLine(
                "terminationAcknowledgementPending=" +
                    "${terminationAcknowledgementJob?.isActive == true}"
            )
            appendLine("audioPermission=${if (microphonePermission) "GRANTED" else "DENIED"}")
            appendLine("webrtcClient=${if (webRtcClient != null) "ACTIVE" else "NONE"}")
            appendLine("stun=stun.l.google.com:19302")
            appendLine("turn=NOT_CONFIGURED")
            appendLine("events:")
            append(events)
        }.trimEnd()
    }

    fun observeActiveSignal(signal: CallSignal?) {
        if (
            signal?.type == CallEventType.INVITE &&
            signaling.isIncomingCall(signal) &&
            _state.value?.callId != signal.callId
        ) {
            handleSignal(signal)
        }
    }

    fun startOutgoing(conversationId: String) {
        if (startingCall) return
        if (_state.value?.status !in setOf(
                null,
                CallUiStatus.ENDED,
                CallUiStatus.END_CONFIRMATION_FAILED,
                CallUiStatus.FAILED
            )
        ) return
        synchronized(diagnosticEvents) { diagnosticEvents.clear() }
        recordDiagnostic("outgoing_start", "conversation=$conversationId")
        startingCall = true
        scope.launch {
            try {
                val invite = signaling.startVoiceCall(conversationId)
                recordDiagnostic(
                    "invite_sent",
                    "callId=${invite.callId}; recipientIdentity=${invite.recipientIdentityId}; protocol=${invite.protocolVersion}"
                )
                val sameSession = _state.value?.callId == invite.callId
                outgoingSignal = invite
                if (!sameSession) {
                    remoteSignal = null
                    incoming = false
                    accepted = false
                    restartingIce = false
                    microphoneMuted = false
                    speakerEnabled = false
                    _state.value = CallUiState(
                        callId = invite.callId,
                        peerIdentityId = invite.recipientIdentityId,
                        status = CallUiStatus.CALLING,
                        isIncoming = false,
                        message = "Llamando…"
                    )
                    onCallSessionStarting(this@CallManager)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (exception: Exception) {
                Log.w(TAG, "No se pudo iniciar la llamada de voz.", exception)
                recordDiagnostic(
                    "outgoing_failed",
                    "${exception.javaClass.simpleName}: ${exception.message ?: "sin detalle"}"
                )
                _state.value = CallUiState(
                    callId = "",
                    peerIdentityId = "",
                    status = CallUiStatus.FAILED,
                    isIncoming = false,
                    message = exception.message ?: "No se pudo iniciar la llamada."
                )
            } finally {
                startingCall = false
            }
        }
    }

    fun acceptIncoming() {
        val invite = remoteSignal ?: return
        if (
            acceptingCall ||
            !incoming ||
            accepted ||
            _state.value?.status != CallUiStatus.INCOMING_RINGING
        ) return
        acceptingCall = true
        scope.launch {
            try {
                ensureMediaConnection()
                accepted = true
                stopRingtone()
                CallNotificationPublisher.cancel(appContext, invite.callId)
                setStatus(CallUiStatus.CONNECTING, "Conectando…")
                onCallSessionStarting(this@CallManager)
                if (!signaling.sendCallEvent(CallEventType.ACCEPT, invite)) {
                    throw IllegalStateException("No se pudo enviar la aceptación.")
                }
                startHeartbeat()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (exception: Exception) {
                Log.w(TAG, "No se pudo aceptar la llamada.", exception)
                recordDiagnostic(
                    "incoming_accept_failed",
                    "${exception.javaClass.simpleName}: ${exception.message ?: "sin detalle"}"
                )
                signaling.sendCallEvent(
                    CallEventType.REJECT,
                    invite,
                    JSONObject().put("reason", "unavailable")
                )
                finish(
                    CallUiStatus.FAILED,
                    exception.message ?: "No se pudo establecer el audio."
                )
            } finally {
                acceptingCall = false
            }
        }
    }

    fun rejectIncoming() {
        val invite = remoteSignal ?: return
        if (incoming && !accepted) {
            val sent = signaling.sendCallEvent(
                CallEventType.REJECT,
                invite,
                JSONObject().put("reason", "declined")
            )
            recordDiagnostic(
                "incoming_rejected",
                "callId=${invite.callId}; reason=declined; sendAccepted=$sent"
            )
        }
        finish(CallUiStatus.ENDED, "Llamada rechazada.")
    }

    fun endCall() {
        if (_state.value?.status == CallUiStatus.ENDING) return
        val context = remoteSignal ?: outgoingSignal ?: return
        val event = when {
            accepted -> CallEventType.END
            incoming -> CallEventType.REJECT
            else -> CallEventType.CANCEL
        }
        val reason = if (event == CallEventType.REJECT) "call_session_ended" else null
        val payload = reason?.let { JSONObject().put("reason", it) }

        if (event == CallEventType.REJECT) {
            val sent = signaling.sendCallEvent(event, context, payload)
            recordDiagnostic(
                "call_end_requested",
                "event=${event.wireValue}; reason=${reason ?: "(none)"}; sendAccepted=$sent"
            )
            finish(
                if (sent) CallUiStatus.ENDED else CallUiStatus.FAILED,
                if (sent) "Llamada finalizada." else "Se perdió la conexión de señalización."
            )
            return
        }

        stopRingtone()
        cleanupMedia()
        setStatus(CallUiStatus.ENDING, "Esperando confirmación del otro dispositivo…")
        terminationAcknowledgementJob = scope.launch {
            delay(TERMINATION_ACK_TIMEOUT_MILLIS)
            if (
                _state.value?.callId == context.callId &&
                _state.value?.status == CallUiStatus.ENDING
            ) {
                recordDiagnostic(
                    "termination_ack_timeout",
                    "event=${event.wireValue}; callId=${context.callId}"
                )
                finish(
                    CallUiStatus.END_CONFIRMATION_FAILED,
                    "No llegó confirmación: el otro dispositivo podría seguir sonando."
                )
            }
        }
        val sent = signaling.sendCallEvent(event, context, payload)
        recordDiagnostic(
            "call_end_requested",
            "event=${event.wireValue}; reason=${reason ?: "(none)"}; sendAccepted=$sent"
        )
        if (!sent) {
            recordDiagnostic(
                "termination_ack_unavailable",
                "reason=termination_event_not_accepted; event=${event.wireValue}"
            )
            finish(
                CallUiStatus.END_CONFIRMATION_FAILED,
                "No se pudo enviar la solicitud de cierre al otro dispositivo."
            )
        }
    }

    fun toggleMicrophone() {
        microphoneMuted = !microphoneMuted
        webRtcClient?.setMicrophoneMuted(microphoneMuted)
        _state.value = _state.value?.copy(microphoneMuted = microphoneMuted)
    }

    fun toggleSpeaker() {
        speakerEnabled = !speakerEnabled
        setSpeakerphoneEnabled(speakerEnabled)
        _state.value = _state.value?.copy(speakerEnabled = speakerEnabled)
    }

    fun setTelecomSpeakerRouteHandler(handler: ((Boolean) -> Unit)?) {
        telecomSpeakerRouteHandler = handler
        handler?.invoke(speakerEnabled)
    }

    fun updateTelecomSpeakerRoute(enabled: Boolean) {
        speakerEnabled = enabled
        _state.value = _state.value?.copy(speakerEnabled = enabled)
    }

    override fun onLocalIceCandidate(candidate: IceCandidate) {
        val context = remoteSignal ?: return
        recordDiagnostic(
            "ice_candidate_local",
            "mid=${candidate.sdpMid ?: "(unknown)"}; mLine=${candidate.sdpMLineIndex}"
        )
        val payload = JSONObject()
            .put("candidate", candidate.sdp)
            .put("sdp_mid", candidate.sdpMid ?: "")
            .put("sdp_mline_index", candidate.sdpMLineIndex)
        if (!signaling.sendCallEvent(CallEventType.ICE_CANDIDATE, context, payload)) {
            Log.w(TAG, "No se pudo enviar un candidato ICE.")
        }
    }

    override fun onIceGatheringStateChanged(state: PeerConnection.IceGatheringState) {
        recordDiagnostic("ice_gathering_state", state.name)
    }

    override fun onConnectionStateChanged(state: MediaConnectionState) {
        recordDiagnostic("webrtc_connection_state", state.name)
        if (_state.value?.status == CallUiStatus.ENDING) return
        when (state) {
            MediaConnectionState.CONNECTED -> {
                restartingIce = false
                recoveryJob?.cancel()
                recoveryJob = null
                setStatus(CallUiStatus.CONNECTED, "Llamada conectada.")
                if (!connectionSignalSent) {
                    connectionSignalSent = true
                    remoteSignal?.let { context ->
                        if (!signaling.sendCallEvent(CallEventType.CONNECTED, context)) {
                            Log.w(TAG, "No se pudo notificar que el audio está conectado.")
                        }
                    }
                }
            }
            MediaConnectionState.DISCONNECTED,
            MediaConnectionState.FAILED -> {
                connectionSignalSent = false
                setStatus(CallUiStatus.RECONNECTING, "Recuperando conexión…")
                startRecoveryWindow()
                restartIce()
            }
            MediaConnectionState.CONNECTING -> {
                if (accepted) setStatus(CallUiStatus.CONNECTING, "Conectando…")
            }
            MediaConnectionState.NEW,
            MediaConnectionState.CLOSED -> Unit
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        if (_state.value != null && _state.value?.status !in setOf(
                CallUiStatus.ENDING,
                CallUiStatus.ENDED,
                CallUiStatus.END_CONFIRMATION_FAILED,
                CallUiStatus.FAILED
            )
        ) {
            endCall()
        }
        cleanupMedia()
        scope.coroutineContext[Job]?.cancel()
    }

    private fun handleSignal(signal: CallSignal) {
        if (closed.get()) return
        val current = _state.value
        val signalDetail =
            "type=${signal.type.wireValue}; callId=${signal.callId}; " +
                "senderIdentity=${signal.senderIdentityId}; " +
                "recipientIdentity=${signal.recipientIdentityId}; " +
                "recipientDevice=${signal.recipientDeviceId ?: "(null)"}"
        recordDiagnostic("signal_received", signalDetail)
        if (signal.type == CallEventType.INVITE && current?.status in
            setOf(
                null,
                CallUiStatus.ENDED,
                CallUiStatus.END_CONFIRMATION_FAILED,
                CallUiStatus.FAILED
            )
        ) {
            if (!signaling.isIncomingCall(signal)) {
                outgoingSignal = signal
                remoteSignal = null
                incoming = false
                accepted = false
                acceptingCall = false
                startingCall = false
                _state.value = CallUiState(
                    callId = signal.callId,
                    peerIdentityId = signal.recipientIdentityId,
                    status = CallUiStatus.CALLING,
                    isIncoming = false,
                    message = "Llamando…"
                )
                return
            }
            synchronized(diagnosticEvents) { diagnosticEvents.clear() }
            recordDiagnostic("signal_received", signalDetail)
            remoteSignal = signal
            incoming = true
            accepted = false
            _state.value = CallUiState(
                callId = signal.callId,
                peerIdentityId = signal.senderIdentityId,
                status = CallUiStatus.INCOMING_RINGING,
                isIncoming = true,
                message = "Llamada entrante"
            )
            recordDiagnostic("incoming_session_retained", "callId=${signal.callId}")
            onCallSessionStarting(this)
            startRingtone()
            return
        }
        if (current?.callId != signal.callId) return
        if (
            current.status == CallUiStatus.ENDING &&
            signal.type !in setOf(
                CallEventType.REJECT,
                CallEventType.BUSY,
                CallEventType.END,
                CallEventType.CANCEL,
                CallEventType.TERMINATION_ACK
            )
        ) {
            recordDiagnostic(
                "signal_ignored_while_ending",
                "type=${signal.type.wireValue}"
            )
            return
        }
        remoteSignal = signal
        when (signal.type) {
            CallEventType.RINGING -> {
                cancelOfflineRetry()
                setStatus(CallUiStatus.RINGING, "Esperando respuesta…")
            }
            CallEventType.ACCEPT -> {
                accepted = true
                setStatus(CallUiStatus.CONNECTING, "Conectando…")
                scope.launch { createAndSendOffer() }
                startHeartbeat()
            }
            CallEventType.OFFER -> scope.launch { receiveOffer(signal) }
            CallEventType.ANSWER -> scope.launch { receiveAnswer(signal) }
            CallEventType.ICE_CANDIDATE -> receiveIceCandidate(signal)
            CallEventType.REJECT -> {
                val reason = signal.payload?.optString("reason")?.takeIf { it.isNotBlank() } ?: "(none)"
                recordDiagnostic("call_rejected", "reason=$reason")
                val message = when (reason) {
                    "call_permission_missing" ->
                        "La llamada fue rechazada: el destinatario no ha autorizado esta identidad."
                    "call_peer_blocked" ->
                        "La llamada fue rechazada: el destinatario bloqueó esta identidad."
                    "call_permission_revoked" ->
                        "La llamada fue rechazada: el permiso fue retirado."
                    "recipient_identity_mismatch" ->
                        "La llamada fue rechazada: la identidad receptora no coincide."
                    "recipient_device_mismatch" ->
                        "La llamada fue rechazada: el dispositivo receptor no coincide."
                    "invitation_expired" ->
                        "La llamada fue rechazada: la invitación expiró."
                    "local_identity_missing" ->
                        "La llamada fue rechazada: el destinatario no tiene una identidad activa."
                    "local_device_missing" ->
                        "La llamada fue rechazada: el destinatario no tiene un dispositivo activo."
                    "realtime_server_missing" ->
                        "La llamada fue rechazada: el servidor Realtime no está disponible."
                    "call_permission_check_failed" ->
                        "La llamada fue rechazada: no se pudo verificar el permiso local."
                    "call_session_ended" ->
                        "La llamada se cerró en el dispositivo receptor antes de responder."
                    "declined" -> "La llamada fue rechazada."
                    "unavailable" -> "La llamada fue rechazada porque el destinatario no está disponible."
                    else -> "La llamada fue rechazada ($reason)."
                }
                finish(CallUiStatus.ENDED, message)
            }
            CallEventType.BUSY -> {
                recordDiagnostic("call_busy", "reason=${signal.payload?.optString("reason") ?: "(none)"}")
                finish(CallUiStatus.ENDED, "La otra persona está ocupada.")
            }
            CallEventType.END -> {
                acknowledgeRemoteTermination(signal, "La llamada finalizó.")
            }
            CallEventType.CANCEL -> {
                val missedIncomingCall = incoming && !accepted
                acknowledgeRemoteTermination(signal, "La llamada fue cancelada.")
                if (missedIncomingCall) {
                    onIncomingCallMissed(signal, diagnosticReport())
                }
            }
            CallEventType.TERMINATION_ACK -> {
                if (current.status !in setOf(
                        CallUiStatus.ENDING,
                        CallUiStatus.END_CONFIRMATION_FAILED
                    )
                ) {
                    recordDiagnostic(
                        "termination_ack_ignored",
                        "reason=not_waiting; status=${current.status.name}"
                    )
                    return
                }
                recordDiagnostic(
                    "termination_ack_received",
                    "callId=${signal.callId}; sender=${signal.senderIdentityId}"
                )
                finish(CallUiStatus.ENDED, "El otro dispositivo confirmó el cierre.")
            }
            CallEventType.TIMEOUT -> {
                recordDiagnostic("call_timeout", "invitationExpired=true")
                val missedIncomingCall = incoming && !accepted
                finish(CallUiStatus.ENDED, "La invitación expiró.")
                if (missedIncomingCall) {
                    onIncomingCallMissed(signal, diagnosticReport())
                }
            }
            CallEventType.INVITATION_CANCELLED ->
                finish(CallUiStatus.ENDED, "La llamada se respondió desde otro dispositivo.")
            CallEventType.CONNECTED,
            CallEventType.INVITE,
            CallEventType.HEARTBEAT -> Unit
        }
    }

    private fun acknowledgeRemoteTermination(signal: CallSignal, message: String) {
        recordDiagnostic(
            "remote_termination_received",
            "type=${signal.type.wireValue}; callId=${signal.callId}"
        )
        finish(CallUiStatus.ENDED, message)
        val sent = signaling.sendCallEvent(CallEventType.TERMINATION_ACK, signal)
        recordDiagnostic(
            "termination_ack_sent",
            "callId=${signal.callId}; sendAccepted=$sent"
        )
    }

    private fun handleError(error: RealtimeInboundEvent.Error) {
        recordDiagnostic("realtime_error", "code=${error.code}; message=${error.message}")
        if (error.code == "call_not_found") {
            val active = _state.value
            if (active?.status in setOf(
                    CallUiStatus.ENDED,
                    CallUiStatus.END_CONFIRMATION_FAILED,
                    CallUiStatus.FAILED
                )
            ) {
                return
            }
        }
        if (error.code == "call_rate_limited" || error.code == "call_duplicate_event") {
            Log.w(TAG, "Realtime rechazó un evento de llamada: ${error.code}")
            return
        }
        if (error.code == "call_recipient_offline") {
            val context = outgoingSignal
            if (context != null && _state.value?.status !in setOf(
                    CallUiStatus.ENDING,
                    CallUiStatus.ENDED,
                    CallUiStatus.END_CONFIRMATION_FAILED,
                    CallUiStatus.FAILED
                )
            ) {
                setStatus(
                    CallUiStatus.RINGING,
                    "El destinatario está desconectado. Reintentando automáticamente…"
                )
                recordDiagnostic(
                    "offline_retry_started",
                    "callId=${context.callId}; peerIdentityId=${context.recipientIdentityId}"
                )
                startOfflineRetry(context)
                return
            }
        }
        val active = _state.value ?: return
        if (active.status == CallUiStatus.ENDING) {
            recordDiagnostic(
                "termination_confirmation_error",
                "code=${error.code}; message=${error.message}"
            )
            finish(
                CallUiStatus.END_CONFIRMATION_FAILED,
                "Falló la confirmación de cierre: ${error.message}"
            )
            return
        }
        if (active.status in setOf(
                CallUiStatus.ENDED,
                CallUiStatus.END_CONFIRMATION_FAILED,
                CallUiStatus.FAILED
            )
        ) return
        finish(CallUiStatus.FAILED, error.message)
    }

    private fun startOfflineRetry(context: CallSignal) {
        if (offlineRetryJob?.isActive == true) return
        offlineRetryCount = 0
        offlineRetryJob = scope.launch {
            val now = System.currentTimeMillis()
            val windowExpiresAt = now + 30_000L
            while (System.currentTimeMillis() < windowExpiresAt) {
                delay(2_000L)
                if (closed.get()) return@launch
                val active = _state.value ?: return@launch
                if (active.status in setOf(
                        CallUiStatus.ENDING,
                        CallUiStatus.ENDED,
                        CallUiStatus.END_CONFIRMATION_FAILED,
                        CallUiStatus.FAILED
                    )
                ) {
                    return@launch
                }
                offlineRetryCount += 1
                val retryAt = System.currentTimeMillis()
                val retryContext = context.copy(
                    createdAt = retryAt,
                    expiresAt = retryAt + 30_000L
                )
                val sent = signaling.sendCallEvent(
                    CallEventType.INVITE,
                    retryContext
                )
                recordDiagnostic(
                    "offline_retry",
                    "attempt=$offlineRetryCount; sent=$sent"
                )
                if (!sent) {
                    setStatus(
                        CallUiStatus.RINGING,
                        "Esperando reconexión. Reintentando automáticamente…"
                    )
                }
            }
            if (_state.value?.status !in setOf(
                    CallUiStatus.ENDING,
                    CallUiStatus.ENDED,
                    CallUiStatus.END_CONFIRMATION_FAILED,
                    CallUiStatus.FAILED
                )
            ) {
                recordDiagnostic(
                    "offline_retry_expired",
                    "attempts=$offlineRetryCount"
                )
                finish(
                    CallUiStatus.FAILED,
                    "El destinatario no se conectó durante el periodo de reintento."
                )
            }
        }
    }

    private fun cancelOfflineRetry() {
        offlineRetryJob?.cancel()
        offlineRetryJob = null
    }

    private suspend fun createAndSendOffer(iceRestart: Boolean = false) {
        try {
            if (_state.value?.status in setOf(
                    CallUiStatus.ENDING,
                    CallUiStatus.ENDED,
                    CallUiStatus.END_CONFIRMATION_FAILED,
                    CallUiStatus.FAILED
                )
            ) {
                recordDiagnostic(
                    "webrtc_offer_skipped",
                    "reason=call_finished; iceRestart=$iceRestart"
                )
                return
            }
            ensureMediaConnection()
            val description = requireNotNull(webRtcClient).createOffer(iceRestart)
            recordDiagnostic(
                "webrtc_offer",
                "created=true; iceRestart=$iceRestart; sdpType=${description.type}"
            )
            val context = requireNotNull(remoteSignal) {
                "No se recibió la aceptación de la llamada."
            }
            if (!signaling.sendCallEvent(
                    CallEventType.OFFER,
                    context,
                    sdpPayload(description.type, description.value)
                )
            ) {
                throw IllegalStateException("No se pudo enviar la oferta WebRTC.")
            }
            recordDiagnostic("webrtc_offer_sent", "sent=true")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (exception: Exception) {
            Log.w(TAG, "No se pudo crear la oferta WebRTC.", exception)
            recordDiagnostic(
                "webrtc_offer_failed",
                "${exception.javaClass.simpleName}: ${exception.message ?: "sin detalle"}"
            )
            finish(CallUiStatus.FAILED, "No se pudo iniciar el audio.")
        }
    }

    private suspend fun receiveOffer(signal: CallSignal) {
        try {
            if (_state.value?.status in setOf(
                    CallUiStatus.ENDING,
                    CallUiStatus.ENDED,
                    CallUiStatus.END_CONFIRMATION_FAILED,
                    CallUiStatus.FAILED
                )
            ) {
                recordDiagnostic("webrtc_offer_ignored", "reason=call_finished")
                return
            }
            val (type, sdp) = readSdp(signal)
            ensureMediaConnection()
            requireNotNull(webRtcClient).setRemoteDescription(type, sdp)
            remoteDescriptionSet = true
            flushRemoteCandidates()
            val answer = requireNotNull(webRtcClient).createAnswer()
            if (!signaling.sendCallEvent(
                    CallEventType.ANSWER,
                    signal,
                    sdpPayload(answer.type, answer.value)
                )
            ) {
                throw IllegalStateException("No se pudo enviar la respuesta WebRTC.")
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            Log.w(TAG, "No se pudo procesar la oferta WebRTC.")
            finish(CallUiStatus.FAILED, "No se pudo iniciar el audio.")
        }
    }

    private suspend fun receiveAnswer(signal: CallSignal) {
        try {
            if (_state.value?.status in setOf(
                    CallUiStatus.ENDING,
                    CallUiStatus.ENDED,
                    CallUiStatus.END_CONFIRMATION_FAILED,
                    CallUiStatus.FAILED
                )
            ) {
                recordDiagnostic("webrtc_answer_ignored", "reason=call_finished")
                return
            }
            val (type, sdp) = readSdp(signal)
            requireNotNull(webRtcClient).setRemoteDescription(type, sdp)
            remoteDescriptionSet = true
            flushRemoteCandidates()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            Log.w(TAG, "No se pudo procesar la respuesta WebRTC.")
            finish(CallUiStatus.FAILED, "No se pudo conectar el audio.")
        }
    }

    private fun receiveIceCandidate(signal: CallSignal) {
        try {
            val payload = requireNotNull(signal.payload) {
                "El candidato ICE no contiene datos."
            }
            val candidate = IceCandidate(
                payload.getString("sdp_mid").takeIf(String::isNotEmpty),
                payload.getInt("sdp_mline_index"),
                payload.getString("candidate")
            )
            if (!remoteDescriptionSet) {
                pendingRemoteCandidates += candidate
            } else if (webRtcClient?.addRemoteIceCandidate(candidate) != true) {
                Log.w(TAG, "WebRTC no aceptó un candidato ICE remoto.")
            }
        } catch (_: Exception) {
            Log.w(TAG, "Se ignoró un candidato ICE inválido.")
        }
    }

    private fun flushRemoteCandidates() {
        val client = webRtcClient ?: return
        pendingRemoteCandidates.forEach { candidate ->
            if (!client.addRemoteIceCandidate(candidate)) {
                Log.w(TAG, "WebRTC no aceptó un candidato ICE en cola.")
            }
        }
        pendingRemoteCandidates.clear()
    }

    private fun ensureMediaConnection() {
        if (webRtcClient != null) return
        check(
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
        ) { "Se necesita permiso de micrófono para la llamada." }
        acquireAudioFocus()
        webRtcClient = WebRtcClient(appContext, this)
        webRtcClient?.prepareAudioConnection()
        registerNetworkCallback()
    }

    private fun startHeartbeat() {
        if (heartbeatJob?.isActive == true) return
        heartbeatJob = scope.launch {
            while (true) {
                delay(HEARTBEAT_INTERVAL_MILLIS)
                val context = remoteSignal ?: continue
                if (!signaling.sendCallEvent(CallEventType.HEARTBEAT, context)) {
                    Log.w(TAG, "No se pudo renovar el lease temporal de la llamada.")
                }
            }
        }
    }

    private fun startRecoveryWindow() {
        if (recoveryJob?.isActive == true) return
        recoveryJob = scope.launch {
            delay(RECOVERY_TIMEOUT_MILLIS)
            if (_state.value?.status == CallUiStatus.RECONNECTING) {
                finish(CallUiStatus.FAILED, "No se pudo recuperar la conexión de audio.")
            }
        }
    }

    private fun restartIce() {
        if (!accepted || restartingIce || closed.get()) return
        restartingIce = true
        scope.launch { createAndSendOffer(iceRestart = true) }
    }

    private fun registerNetworkCallback() {
        if (networkCallback != null) return
        val firstAvailableNetwork = AtomicBoolean(true)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (!firstAvailableNetwork.compareAndSet(true, false)) {
                    restartIce()
                }
            }
        }
        try {
            connectivityManager.registerDefaultNetworkCallback(callback)
            networkCallback = callback
        } catch (exception: Exception) {
            Log.w(TAG, "No se pudo registrar la detección de cambios de red.", exception)
        }
    }

    private fun acquireAudioFocus() {
        savedAudioMode = audioManager.mode
        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
        setSpeakerphoneEnabled(false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val attributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(attributes)
                .setOnAudioFocusChangeListener { }
                .build()
            audioFocusRequest = request
            check(audioManager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                "No se pudo obtener el foco de audio."
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun setSpeakerphoneEnabled(enabled: Boolean) {
        val routeHandler = telecomSpeakerRouteHandler
        if (routeHandler != null) {
            routeHandler(enabled)
        } else {
            audioManager.isSpeakerphoneOn = enabled
        }
    }

    private fun releaseAudioFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioFocusRequest?.let(audioManager::abandonAudioFocusRequest)
            audioFocusRequest = null
        }
        savedAudioMode?.let { audioManager.mode = it }
        savedAudioMode = null
        setSpeakerphoneEnabled(false)
    }

    private fun startRingtone() {
        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE) ?: return
        ringtone = RingtoneManager.getRingtone(appContext, uri)?.apply {
            setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            setLooping(true)
            play()
        }
    }

    private fun stopRingtone() {
        ringtone?.stop()
        ringtone = null
    }

    private fun finish(status: CallUiStatus, message: String) {
        val callId = _state.value?.callId
        recordDiagnostic("call_finished", "status=${status.name}; message=$message")
        terminationAcknowledgementJob?.cancel()
        terminationAcknowledgementJob = null
        if (!callId.isNullOrBlank()) {
            CallNotificationPublisher.cancel(appContext, callId)
        }
        cancelOfflineRetry()
        stopRingtone()
        heartbeatJob?.cancel()
        heartbeatJob = null
        recoveryJob?.cancel()
        recoveryJob = null
        cleanupMedia()
        if (!callId.isNullOrBlank()) signaling.clearActiveCall(callId)
        _state.value = _state.value?.copy(status = status, message = message)
        outgoingSignal = null
        remoteSignal = null
        accepted = false
        incoming = false
        restartingIce = false
        microphoneMuted = false
        speakerEnabled = false
        remoteDescriptionSet = false
        connectionSignalSent = false
        pendingRemoteCandidates.clear()
    }

    private fun cleanupMedia() {
        cancelOfflineRetry()
        heartbeatJob?.cancel()
        heartbeatJob = null
        recoveryJob?.cancel()
        recoveryJob = null
        networkCallback?.let {
            try {
                connectivityManager.unregisterNetworkCallback(it)
            } catch (exception: IllegalArgumentException) {
                Log.w(TAG, "La observación de red ya estaba cerrada.", exception)
            }
        }
        networkCallback = null
        webRtcClient?.close()
        webRtcClient = null
        releaseAudioFocus()
    }

    private fun setStatus(status: CallUiStatus, message: String) {
        recordDiagnostic("call_status", "status=${status.name}; message=$message")
        _state.value = _state.value?.copy(status = status, message = message)
    }

    private fun recordDiagnostic(event: String, detail: String) {
        val timestamp = SimpleDateFormat(
            "yyyy-MM-dd'T'HH:mm:ss.SSSZ",
            Locale.US
        ).format(Date())
        synchronized(diagnosticEvents) {
            diagnosticEvents += "$timestamp $event: $detail"
            if (diagnosticEvents.size > 200) {
                diagnosticEvents.removeAt(0)
            }
        }
    }

    private fun sdpPayload(type: String, sdp: String) =
        JSONObject().put("sdp_type", type).put("sdp", sdp)

    private fun readSdp(signal: CallSignal): Pair<String, String> {
        val payload = requireNotNull(signal.payload) { "La descripción WebRTC está vacía." }
        val type = payload.getString("sdp_type")
        require(type == "offer" || type == "answer") {
            "El tipo de descripción WebRTC no es válido."
        }
        return type to payload.getString("sdp")
    }
}
