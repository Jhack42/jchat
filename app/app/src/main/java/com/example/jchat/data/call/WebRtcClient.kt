package com.example.jchat.data.call

import android.content.Context
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

internal data class LocalSdp(val type: String, val value: String)

internal enum class MediaConnectionState {
    NEW,
    CONNECTING,
    CONNECTED,
    DISCONNECTED,
    FAILED,
    CLOSED
}

internal class WebRtcClient(
    context: Context,
    private val listener: Listener
) {
    internal interface Listener {
        fun onLocalIceCandidate(candidate: IceCandidate)
        fun onIceGatheringStateChanged(state: PeerConnection.IceGatheringState)
        fun onConnectionStateChanged(state: MediaConnectionState)
    }

    companion object {
        private val initialized = AtomicBoolean(false)
        private const val AUDIO_TRACK_ID = "jchat-audio"
        private const val MEDIA_STREAM_ID = "jchat-stream"
        private const val STUN_URL = "stun:stun.l.google.com:19302"

        private fun initialize(context: Context) {
            if (initialized.compareAndSet(false, true)) {
                PeerConnectionFactory.initialize(
                    PeerConnectionFactory.InitializationOptions
                        .builder(context.applicationContext)
                        .createInitializationOptions()
                )
            }
        }
    }

    private val factory: PeerConnectionFactory
    private var peerConnection: PeerConnection? = null
    private var audioSource: AudioSource? = null
    private var audioTrack: AudioTrack? = null
    private var closed = false

    init {
        initialize(context)
        factory = PeerConnectionFactory.builder().createPeerConnectionFactory()
    }

    suspend fun createOffer(iceRestart: Boolean = false): LocalSdp {
        val connection = ensurePeerConnection()
        if (iceRestart) connection.restartIce()
        val description = createDescription(connection, isOffer = true)
        setLocalDescription(connection, description)
        return LocalSdp(description.type.canonicalForm(), description.description)
    }

    suspend fun createAnswer(): LocalSdp {
        val connection = ensurePeerConnection()
        val description = createDescription(connection, isOffer = false)
        setLocalDescription(connection, description)
        return LocalSdp(description.type.canonicalForm(), description.description)
    }

    fun prepareAudioConnection() {
        ensurePeerConnection()
    }

    suspend fun setRemoteDescription(type: String, value: String) {
        val connection = ensurePeerConnection()
        val description = SessionDescription(
            SessionDescription.Type.fromCanonicalForm(type),
            value
        )
        suspendCancellableCoroutine { continuation ->
            connection.setRemoteDescription(
                object : SdpObserver {
                    override fun onCreateSuccess(description: SessionDescription?) = Unit

                    override fun onSetSuccess() {
                        if (continuation.isActive) continuation.resume(Unit)
                    }

                    override fun onCreateFailure(error: String?) = Unit

                    override fun onSetFailure(error: String?) {
                        if (continuation.isActive) {
                            continuation.resumeWithException(
                                IllegalStateException(error ?: "No se pudo aplicar la descripción remota.")
                            )
                        }
                    }
                },
                description
            )
        }
    }

    fun addRemoteIceCandidate(candidate: IceCandidate): Boolean =
        peerConnection?.addIceCandidate(candidate) == true

    fun setMicrophoneMuted(muted: Boolean) {
        audioTrack?.setEnabled(!muted)
    }

    fun close() {
        if (closed) return
        closed = true
        peerConnection?.close()
        peerConnection?.dispose()
        peerConnection = null
        audioTrack?.dispose()
        audioTrack = null
        audioSource?.dispose()
        audioSource = null
        factory.dispose()
        listener.onConnectionStateChanged(MediaConnectionState.CLOSED)
    }

    private fun ensurePeerConnection(): PeerConnection {
        check(!closed) { "La conexión multimedia ya fue cerrada." }
        peerConnection?.let { return it }

        val audioConstraints = MediaConstraints()
        audioSource = factory.createAudioSource(audioConstraints)
        audioTrack = factory.createAudioTrack(
            AUDIO_TRACK_ID,
            requireNotNull(audioSource)
        ).apply { setEnabled(true) }

        val iceServers = listOf(
            PeerConnection.IceServer.builder(STUN_URL).createIceServer()
        )
        val configuration = PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
        }
        val connection = factory.createPeerConnection(configuration, createObserver())
            ?: throw IllegalStateException("No se pudo crear la conexión WebRTC.")
        if (connection.addTrack(audioTrack, listOf(MEDIA_STREAM_ID)) == null) {
            connection.dispose()
            throw IllegalStateException("No se pudo añadir la pista de audio.")
        }
        peerConnection = connection
        return connection
    }

    private fun createObserver() = object : PeerConnection.Observer {
        override fun onSignalingChange(state: PeerConnection.SignalingState) = Unit

        override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {
            val mapped = when (state) {
                PeerConnection.IceConnectionState.NEW -> MediaConnectionState.NEW
                PeerConnection.IceConnectionState.CHECKING -> MediaConnectionState.CONNECTING
                PeerConnection.IceConnectionState.CONNECTED,
                PeerConnection.IceConnectionState.COMPLETED -> MediaConnectionState.CONNECTED
                PeerConnection.IceConnectionState.DISCONNECTED -> MediaConnectionState.DISCONNECTED
                PeerConnection.IceConnectionState.FAILED -> MediaConnectionState.FAILED
                PeerConnection.IceConnectionState.CLOSED -> MediaConnectionState.CLOSED
            }
            listener.onConnectionStateChanged(mapped)
        }

        override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit

        override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) {
            listener.onIceGatheringStateChanged(state)
        }

        override fun onIceCandidate(candidate: IceCandidate) {
            listener.onLocalIceCandidate(candidate)
        }

        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) = Unit

        override fun onAddStream(stream: MediaStream) = Unit

        override fun onRemoveStream(stream: MediaStream) = Unit

        override fun onDataChannel(dataChannel: DataChannel) = Unit

        override fun onRenegotiationNeeded() = Unit

        override fun onAddTrack(receiver: RtpReceiver, streams: Array<out MediaStream>) = Unit

        override fun onTrack(transceiver: RtpTransceiver) = Unit
    }

    private suspend fun createDescription(
        connection: PeerConnection,
        isOffer: Boolean
    ): SessionDescription = suspendCancellableCoroutine { continuation ->
        val observer = object : SdpObserver {
            override fun onCreateSuccess(description: SessionDescription?) {
                if (description == null) {
                    if (continuation.isActive) {
                        continuation.resumeWithException(
                            IllegalStateException("WebRTC devolvió una descripción vacía.")
                        )
                    }
                } else if (continuation.isActive) {
                    continuation.resume(description)
                }
            }

            override fun onSetSuccess() = Unit

            override fun onCreateFailure(error: String?) {
                if (continuation.isActive) {
                    continuation.resumeWithException(
                        IllegalStateException(error ?: "No se pudo crear la descripción WebRTC.")
                    )
                }
            }

            override fun onSetFailure(error: String?) = Unit
        }
        if (isOffer) connection.createOffer(observer, MediaConstraints())
        else connection.createAnswer(observer, MediaConstraints())
    }

    private suspend fun setLocalDescription(
        connection: PeerConnection,
        description: SessionDescription
    ) {
        suspendCancellableCoroutine { continuation ->
            connection.setLocalDescription(
                object : SdpObserver {
                    override fun onCreateSuccess(description: SessionDescription?) = Unit

                    override fun onSetSuccess() {
                        if (continuation.isActive) continuation.resume(Unit)
                    }

                    override fun onCreateFailure(error: String?) = Unit

                    override fun onSetFailure(error: String?) {
                        if (continuation.isActive) {
                            continuation.resumeWithException(
                                IllegalStateException(error ?: "No se pudo aplicar la descripción local.")
                            )
                        }
                    }
                },
                description
            )
        }
    }
}
