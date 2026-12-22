package com.example.jchat.data.realtime

import android.util.Log
import com.example.jchat.data.auth.JChatApi
import com.example.jchat.data.auth.JChatApiException
import com.example.jchat.data.auth.RemoteIdentityStatus
import com.example.jchat.data.auth.ServerConfigStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString.Companion.toByteString
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URI
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

sealed interface RealtimeInboundEvent {
    data class Error(
        val code: String,
        val message: String
    ) : RealtimeInboundEvent

    data class Delivery(
        val messageId: String,
        val operationId: String,
        val conversationId: String?,
        val senderIdentityId: String,
        val senderDeviceId: String,
        val encryptedPayload: String,
        val clientCreatedAt: Long?,
        val senderSequence: Long?,
        val acceptedAt: Long
    ) : RealtimeInboundEvent

    data class Acknowledgment(
        val messageId: String,
        val operationId: String,
        val senderIdentityId: String,
        val senderDeviceId: String,
        val recipientIdentityId: String,
        val recipientDeviceId: String,
        val status: String,
        val acceptedAt: Long?
    ) : RealtimeInboundEvent

    data class Read(
        val messageId: String,
        val operationId: String,
        val senderIdentityId: String,
        val senderDeviceId: String,
        val recipientIdentityId: String = "",
        val recipientDeviceId: String = ""
    ) : RealtimeInboundEvent

    data class MessageDeleted(
        val messageId: String,
        val conversationId: String,
        val senderIdentityId: String,
        val senderDeviceId: String,
        val recipientIdentityId: String,
        val clientCreatedAt: Long,
        val deletedAt: Long
    ) : RealtimeInboundEvent

    data class MessageDeletionAcknowledgment(
        val messageId: String,
        val status: String
    ) : RealtimeInboundEvent

    data class MessageDeletionConfirmation(
        val messageId: String,
        val senderIdentityId: String,
        val recipientIdentityId: String,
        val clientCreatedAt: Long,
        val deletedAt: Long,
        val status: String,
        val diagnostic: String?
    ) : RealtimeInboundEvent

    data class RecipientOnline(
        val recipientIdentityId: String,
        val recipientDeviceId: String
    ) : RealtimeInboundEvent

    data class CallEvent(val signal: CallSignal) : RealtimeInboundEvent

    data class FileTransferOffer(
        val transferId: String,
        val conversationId: String,
        val senderIdentityId: String,
        val senderDeviceId: String,
        val recipientIdentityId: String,
        val recipientDeviceId: String,
        val fileName: String,
        val mimeType: String,
        val fileSize: Long,
        val totalChunks: Int,
        val chunkSize: Int,
        val fileSha256: String,
        val clientCreatedAt: Long?,
        val resume: Boolean
    ) : RealtimeInboundEvent
    data class FileTransferStatus(val transferId: String, val status: String) : RealtimeInboundEvent
    data class FileTransferAccept(
        val transferId: String,
        val recipientIdentityId: String,
        val recipientDeviceId: String,
        val receivedChunks: List<Int>
    ) : RealtimeInboundEvent
    data class FileChunkAck(
        val transferId: String,
        val recipientIdentityId: String,
        val recipientDeviceId: String,
        val chunkIndex: Int,
        val chunkSha256: String
    ) : RealtimeInboundEvent
    data class FileTransferComplete(
        val transferId: String,
        val recipientIdentityId: String,
        val recipientDeviceId: String,
        val fileSha256: String
    ) : RealtimeInboundEvent
    data class FileTransferCancelled(val transferId: String) : RealtimeInboundEvent
    data class FileTransferError(
        val transferId: String,
        val code: String,
        val message: String
    ) : RealtimeInboundEvent

    data class HistoryTransferRequest(
        val transferId: String,
        val senderIdentityId: String,
        val senderDeviceId: String,
        val recipientIdentityId: String,
        val recipientDeviceId: String,
        val signature: String
    ) : RealtimeInboundEvent

    data class HistoryTransferAck(
        val transferId: String,
        val snapshotId: String,
        val blockId: String,
        val operationId: String,
        val blockIndex: Int,
        val blockHash: String,
        val recipientIdentityId: String,
        val recipientDeviceId: String,
        val signature: String
    ) : RealtimeInboundEvent

    data class HistoryTransferResume(
        val transferId: String,
        val snapshotId: String,
        val receivedBlocks: List<Int>,
        val recipientIdentityId: String,
        val recipientDeviceId: String,
        val signature: String
    ) : RealtimeInboundEvent

    data class HistoryTransferCancel(
        val transferId: String,
        val reason: String,
        val senderIdentityId: String,
        val senderDeviceId: String,
        val recipientIdentityId: String,
        val recipientDeviceId: String,
        val signature: String
    ) : RealtimeInboundEvent

    data class HistoryTransferComplete(
        val transferId: String,
        val snapshotId: String,
        val snapshotHash: String,
        val recipientIdentityId: String,
        val recipientDeviceId: String,
        val signature: String
    ) : RealtimeInboundEvent

    data class BinaryFrame(val bytes: ByteArray) : RealtimeInboundEvent

    data class ProfileAvatarPolicyUpdate(
        val ownerIdentityId: String,
        val ownerUserId: String?,
        val policy: ProfileAvatarPolicy,
        val signature: String
    ) : RealtimeInboundEvent

    data class ProfileAvatarPolicyResult(
        val status: String
    ) : RealtimeInboundEvent

    data class ProfileAvatarUpdated(
        val ownerIdentityId: String,
        val ownerUserId: String?,
        val manifest: ProfileAvatarManifest,
        val signature: String,
        val policy: ProfileAvatarPolicy,
        val policySignature: String
    ) : RealtimeInboundEvent

    data class ProfileAvatarResult(
        val requestId: String,
        val status: String
    ) : RealtimeInboundEvent

    data class ProfileAvatarSyncRequest(
        val requestId: String,
        val requesterIdentityRef: String,
        val requesterIdentityId: String,
        val requesterDeviceId: String,
        val knownVersion: Long,
        val knownManifestHash: String
    ) : RealtimeInboundEvent

    data class ProfileAvatarSyncStatus(
        val requestId: String,
        val status: String
    ) : RealtimeInboundEvent

    data class ProfileAvatarState(
        val requestId: String,
        val ownerIdentityId: String,
        val ownerUserId: String?,
        val manifest: ProfileAvatarManifest,
        val signature: String,
        val policy: ProfileAvatarPolicy,
        val policySignature: String,
        val imageBytes: String?
    ) : RealtimeInboundEvent

    data class ProfileNameUpdated(
        val ownerIdentityId: String,
        val ownerUserId: String,
        val ownerIdentityRef: String,
        val username: String,
        val updatedAt: Long
    ) : RealtimeInboundEvent

    data class ProfileNameUpdateResult(
        val status: String,
        val queuedRecipients: Int
    ) : RealtimeInboundEvent

    data class ContactNamesSyncRequest(
        val requestId: String,
        val requesterIdentityId: String,
        val requesterDeviceId: String
    ) : RealtimeInboundEvent

    data class ContactNamesSyncState(
        val requestId: String,
        val ownerIdentityId: String,
        val contacts: List<ContactNameEntry>
    ) : RealtimeInboundEvent
}

data class ContactNameEntry(
    val contactIdentityId: String,
    val contactIdentityRef: String?,
    val localName: String?
)

enum class RealtimeConnectionState {
    IDLE,
    CONNECTING,
    CONNECTED,
    UNAVAILABLE
}

sealed interface RealtimeSendResult {
    data class Acknowledged(val status: String, val acceptedAt: Long?) : RealtimeSendResult
    data object NotConnected : RealtimeSendResult
    data object Timeout : RealtimeSendResult
}

internal fun RealtimeInboundEvent.Acknowledgment.isForRecipient(
    identityId: String,
    deviceId: String
): Boolean =
    recipientIdentityId == identityId && recipientDeviceId == deviceId

data class RealtimePresenceStatus(
    val state: RealtimeConnectionState,
    val message: String,
    val diagnostic: String = message
) {
    companion object {
        val IDLE = RealtimePresenceStatus(
            RealtimeConnectionState.IDLE,
            "Inicia sesión para comprobar la conexión con Rust.",
            "state=IDLE"
        )
    }
}

class RealtimePresenceClient {
    private enum class SocketOwner {
        NONE,
        PERSISTENT,
        RECOVERY
    }

    private data class PendingAcknowledgment(
        val recipientIdentityId: String,
        val recipientDeviceId: String,
        val result: CompletableDeferred<RealtimeInboundEvent.Acknowledgment>
    )

    private val httpClient = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS)
        .build()
    private val mutableStatus = MutableStateFlow(RealtimePresenceStatus.IDLE)
    val status: StateFlow<RealtimePresenceStatus> = mutableStatus.asStateFlow()
    @Volatile
    private var socket: WebSocket? = null
    private val pendingAcknowledgments =
        ConcurrentHashMap<String, PendingAcknowledgment>()
    private val pendingDurableAcknowledgments =
        ConcurrentHashMap<String, PendingAcknowledgment>()
    private val socketOwner = AtomicReference(SocketOwner.NONE)

    suspend fun maintain(
        serverUrl: String,
        sessionToken: String,
        onInboundEvent: (RealtimeInboundEvent) -> Unit,
        onConnected: () -> Unit = {},
        bindSessionDevice: suspend (RemoteIdentityStatus) -> String = { sessionToken }
    ) {
        while (true) {
            when (socketOwner.get()) {
                SocketOwner.NONE -> {
                    if (socketOwner.compareAndSet(SocketOwner.NONE, SocketOwner.PERSISTENT)) {
                        break
                    }
                }
                SocketOwner.RECOVERY, SocketOwner.PERSISTENT ->
                    delay(RECOVERY_OWNER_WAIT_MILLIS)
            }
        }
        var retryDelayMillis = INITIAL_RETRY_DELAY_MILLIS
        var activeSessionToken = sessionToken
        try {
            while (currentCoroutineContext().isActive) {
                var step = "GET /bak/api/identities/current"
                mutableStatus.value = RealtimePresenceStatus(
                    RealtimeConnectionState.CONNECTING,
                    "Verificando identidad y dispositivo autorizado."
                )
                try {
                    val identity = JChatApi.currentIdentity(serverUrl, activeSessionToken)
                    if (!identity.configured) {
                        val diagnostic = diagnosticHeader(serverUrl, step) +
                            "\nidentity_configured=false"
                        mutableStatus.value = RealtimePresenceStatus(
                            RealtimeConnectionState.UNAVAILABLE,
                            "Quarkus respondió identity_configured=false.",
                            diagnostic
                        )
                        delay(jitteredRetryDelayMillis(MAX_RETRY_DELAY_MILLIS))
                        continue
                    }
                    val deviceId = identity.sessionDeviceId
                    if (deviceId.isNullOrBlank() || deviceId == "null") {
                        val boundToken = bindSessionDevice(identity)
                        if (boundToken.isBlank()) {
                            val diagnostic = diagnosticHeader(serverUrl, step) +
                                "\nidentity_configured=true\nsession_device_id=null"
                            mutableStatus.value = RealtimePresenceStatus(
                                RealtimeConnectionState.UNAVAILABLE,
                                "Esta sesión todavía no está vinculada a un dispositivo.",
                                diagnostic
                            )
                            delay(jitteredRetryDelayMillis(MAX_RETRY_DELAY_MILLIS))
                            continue
                        }
                        val boundIdentity = JChatApi.currentIdentity(serverUrl, boundToken)
                        val boundDeviceId = boundIdentity.sessionDeviceId
                            ?: throw IllegalStateException(
                                "El servidor no confirmó el dispositivo de la sesión."
                            )
                        activeSessionToken = boundToken
                        val accessToken = JChatApi.realtimeAccessToken(
                            serverUrl,
                            activeSessionToken,
                            boundDeviceId
                        )
                        val url = webSocketUrl(serverUrl)
                        step = "WebSocket $url"
                        mutableStatus.value = RealtimePresenceStatus(
                            RealtimeConnectionState.CONNECTING,
                            "Intentando el handshake WebSocket con Rust."
                        )
                        val connectedAtNanos = AtomicLong(0L)
                        val connected = awaitSocket(
                            serverUrl,
                            accessToken,
                            onInboundEvent,
                            {
                                connectedAtNanos.set(System.nanoTime())
                                onConnected()
                            }
                        )
                        val connectedForMillis = connectedDurationMillis(connectedAtNanos.get())
                        if (connected && connectedForMillis >= STABLE_CONNECTION_MILLIS) {
                            retryDelayMillis = INITIAL_RETRY_DELAY_MILLIS
                        }
                        delay(jitteredRetryDelayMillis(retryDelayMillis))
                        retryDelayMillis = nextReconnectDelayMillis(
                            retryDelayMillis,
                            connectedForMillis
                        )
                        continue
                    }
                    step = "POST /bak/api/identities/devices/$deviceId/realtime-token"
                    val accessToken = JChatApi.realtimeAccessToken(
                        serverUrl,
                        activeSessionToken,
                        deviceId
                    )
                    val url = webSocketUrl(serverUrl)
                    step = "WebSocket $url"
                    mutableStatus.value = RealtimePresenceStatus(
                        RealtimeConnectionState.CONNECTING,
                        "Intentando el handshake WebSocket con Rust."
                    )
                    val connectedAtNanos = AtomicLong(0L)
                    val connected = awaitSocket(
                        serverUrl,
                        accessToken,
                        onInboundEvent,
                        {
                            connectedAtNanos.set(System.nanoTime())
                            onConnected()
                        }
                    )
                    val connectedForMillis = connectedDurationMillis(connectedAtNanos.get())
                    if (connected && connectedForMillis >= STABLE_CONNECTION_MILLIS) {
                        retryDelayMillis = INITIAL_RETRY_DELAY_MILLIS
                    }
                    delay(jitteredRetryDelayMillis(retryDelayMillis))
                    retryDelayMillis = nextReconnectDelayMillis(
                        retryDelayMillis,
                        connectedForMillis
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (exception: Exception) {
                    val message = exception.message
                        ?.lineSequence()
                        ?.firstOrNull()
                        ?.take(180)
                        ?: exception.javaClass.name
                    val diagnostic = (exception as? RealtimeFailureException)?.diagnostic
                        ?: failureDiagnostic(serverUrl, step, exception)
                    mutableStatus.value = RealtimePresenceStatus(
                        RealtimeConnectionState.UNAVAILABLE,
                        message,
                        diagnostic
                    )
                    Log.w(
                        TAG,
                        "Realtime no está conectado; se volverá a intentar.\n$diagnostic",
                        exception
                    )
                    delay(jitteredRetryDelayMillis(retryDelayMillis))
                    retryDelayMillis = nextReconnectDelayMillis(retryDelayMillis, 0L)
                }
            }
        } finally {
            mutableStatus.value = RealtimePresenceStatus.IDLE
            socketOwner.compareAndSet(SocketOwner.PERSISTENT, SocketOwner.NONE)
        }
    }

    fun close() {
        httpClient.dispatcher.cancelAll()
        httpClient.connectionPool.evictAll()
    }

    private fun connectedDurationMillis(connectedAtNanos: Long): Long =
        if (connectedAtNanos == 0L) {
            0L
        } else {
            (System.nanoTime() - connectedAtNanos).coerceAtLeast(0L) / 1_000_000L
        }

    private fun jitteredRetryDelayMillis(baseDelayMillis: Long): Long {
        val minimumDelay = (baseDelayMillis * RETRY_JITTER_MIN_PERCENT / 100L).coerceAtLeast(1L)
        return Random.nextLong(minimumDelay, baseDelayMillis + 1L)
    }

    internal fun nextReconnectDelayMillis(
        currentDelayMillis: Long,
        connectedForMillis: Long
    ): Long =
        if (connectedForMillis >= STABLE_CONNECTION_MILLIS) {
            INITIAL_RETRY_DELAY_MILLIS
        } else {
            (currentDelayMillis * 2).coerceAtMost(MAX_RETRY_DELAY_MILLIS)
        }

    fun closeSocket() {
        socket?.close(1000, "Recovery complete")
    }

    fun send(
        messageId: String,
        conversationId: String,
        recipientIdentityId: String,
        recipientDeviceId: String,
        encryptedPayload: String,
        clientCreatedAt: Long,
        senderSequence: Long,
        operationId: String = messageId
    ): Boolean = sendFrame(
        messageId,
        conversationId,
        recipientIdentityId,
        recipientDeviceId,
        encryptedPayload,
        clientCreatedAt,
        senderSequence,
        operationId
    )

    fun sendFileTransferControl(event: JSONObject): Boolean =
        socket?.send(event.toString()) ?: false

    fun sendFileTransferFrame(frame: ByteArray): Boolean =
        socket?.send(frame.toByteString()) ?: false

    fun sendHistoryTransferStart(
        transferId: String,
        snapshotId: String,
        cutoffCursor: String,
        totalBlocks: Int,
        snapshotHash: String,
        recipientIdentityId: String,
        recipientDeviceId: String,
        signature: String
    ): Boolean = sendProfileMetadata(
        JSONObject()
            .put("type", "history_transfer_start")
            .put("transfer_id", transferId)
            .put("snapshot_id", snapshotId)
            .put("snapshot_cutoff_cursor", cutoffCursor)
            .put("total_blocks", totalBlocks)
            .put("snapshot_hash", snapshotHash)
            .put("recipient_identity_id", recipientIdentityId)
            .put("recipient_device_id", recipientDeviceId)
            .put("signature", signature)
    )

    fun sendHistoryTransferBlock(
        transferId: String,
        snapshotId: String,
        blockId: String,
        operationId: String,
        blockIndex: Int,
        totalBlocks: Int,
        blockHash: String,
        payload: String,
        signature: String
    ): Boolean = sendProfileMetadata(
        JSONObject()
            .put("type", "history_transfer_block")
            .put("transfer_id", transferId)
            .put("snapshot_id", snapshotId)
            .put("block_id", blockId)
            .put("operation_id", operationId)
            .put("block_index", blockIndex)
            .put("total_blocks", totalBlocks)
            .put("block_hash", blockHash)
            .put("payload", payload)
            .put("signature", signature)
    )

    fun sendHistoryTransferCancel(
        transferId: String,
        reason: String,
        signature: String
    ): Boolean = sendProfileMetadata(
        JSONObject()
            .put("type", "history_transfer_cancel")
            .put("transfer_id", transferId)
            .put("reason", reason)
            .put("signature", signature)
    )

    suspend fun sendAndAwaitAcknowledgment(
        messageId: String,
        conversationId: String,
        recipientIdentityId: String,
        recipientDeviceId: String,
        encryptedPayload: String,
        clientCreatedAt: Long,
        senderSequence: Long,
        operationId: String = messageId,
    ): RealtimeSendResult {
        val acknowledgment = CompletableDeferred<RealtimeInboundEvent.Acknowledgment>()
        val pending = PendingAcknowledgment(recipientIdentityId, recipientDeviceId, acknowledgment)
        val previous = pendingAcknowledgments.putIfAbsent(operationId, pending)
        check(previous == null) { "Ya existe una confirmación pendiente para este mensaje." }
        if (!sendFrame(
                messageId,
                conversationId,
                recipientIdentityId,
                recipientDeviceId,
                encryptedPayload,
                clientCreatedAt,
                senderSequence,
                operationId
            )
        ) {
            pendingAcknowledgments.remove(operationId, pending)
            return RealtimeSendResult.NotConnected
        }

        return try {
            withTimeoutOrNull(ACKNOWLEDGMENT_TIMEOUT_MILLIS) {
                acknowledgment.await()
            }?.let { event ->
                RealtimeSendResult.Acknowledged(
                    event.status,
                    event.acceptedAt
                )
            }
                ?: RealtimeSendResult.Timeout
        } finally {
            pendingAcknowledgments.remove(operationId, pending)
        }

    }

    suspend fun sendAndAwaitDurableAcknowledgment(
        messageId: String,
        conversationId: String,
        recipientIdentityId: String,
        recipientDeviceId: String,
        encryptedPayload: String,
        clientCreatedAt: Long,
        senderSequence: Long,
        operationId: String = messageId
    ): RealtimeSendResult {
        val acknowledgment = CompletableDeferred<RealtimeInboundEvent.Acknowledgment>()
        val pending = PendingAcknowledgment(recipientIdentityId, recipientDeviceId, acknowledgment)
        val previous = pendingDurableAcknowledgments.putIfAbsent(operationId, pending)
        check(previous == null) { "Ya existe una confirmación persistente pendiente." }
        if (!sendFrame(
                messageId,
                conversationId,
                recipientIdentityId,
                recipientDeviceId,
                encryptedPayload,
                clientCreatedAt,
                senderSequence,
                operationId
            )
        ) {
            pendingDurableAcknowledgments.remove(operationId, pending)
            return RealtimeSendResult.NotConnected
        }
        return try {
            withTimeoutOrNull(DURABLE_ACKNOWLEDGMENT_TIMEOUT_MILLIS) {
                acknowledgment.await()
            }?.let { event ->
                RealtimeSendResult.Acknowledged(event.status, event.acceptedAt)
            } ?: RealtimeSendResult.Timeout
        } finally {
            pendingDurableAcknowledgments.remove(operationId, pending)
        }
    }

    suspend fun recoverOnce(
        serverUrl: String,
        accessToken: String,
        onInboundEvent: (RealtimeInboundEvent) -> Unit
    ): Boolean {
        if (!socketOwner.compareAndSet(SocketOwner.NONE, SocketOwner.RECOVERY)) {
            return false
        }
        val opened = CompletableDeferred<Unit>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val socketTask = scope.async {
            awaitSocket(
                serverUrl,
                accessToken,
                onInboundEvent,
                onConnected = { opened.complete(Unit) }
            )
        }
        return try {
            withTimeoutOrNull(RECOVERY_CONNECTION_TIMEOUT_MILLIS) {
                opened.await()
            } ?: return false
            delay(RECOVERY_DRAIN_TIMEOUT_MILLIS)
            closeSocket()
            socketTask.await()
            true
        } finally {
            withContext(NonCancellable) {
                socketTask.cancelAndJoin()
                scope.cancel()
                socketOwner.compareAndSet(SocketOwner.RECOVERY, SocketOwner.NONE)
            }
        }
    }

    private fun sendFrame(
        messageId: String,
        conversationId: String,
        recipientIdentityId: String,
        recipientDeviceId: String,
        encryptedPayload: String,
        clientCreatedAt: Long,
        senderSequence: Long,
        operationId: String
    ): Boolean = socket?.send(
        JSONObject()
            .put("type", "send")
            .put("message_id", messageId)
            .put("operation_id", operationId)
            .put("kind", "MESSAGE_CREATED")
            .put("conversation_id", conversationId)
            .put("recipient_identity_id", recipientIdentityId)
            .put("recipient_device_id", recipientDeviceId)
            .put("encrypted_payload", encryptedPayload)
            .put("client_created_at", clientCreatedAt)
            .put("sender_sequence", senderSequence)
            .toString()
    ) ?: false

    fun acknowledge(
        messageId: String,
        senderIdentityId: String,
        senderDeviceId: String,
        operationId: String = messageId
    ): Boolean = socket?.send(
        JSONObject()
            .put("type", "acknowledgment")
            .put("message_id", messageId)
            .put("operation_id", operationId)
            .put("sender_identity_id", senderIdentityId)
            .put("sender_device_id", senderDeviceId)
            .toString()
    ) ?: false

    fun sendCallSignal(
        type: CallEventType,
        callId: String,
        recipientIdentityId: String,
        recipientDeviceId: String?,
        kind: CallKind,
        createdAt: Long,
        expiresAt: Long,
        payload: JSONObject? = null
    ): Boolean {
        require(type.clientSendable) { "El evento de llamada solo puede enviarlo el servidor." }
        UUID.fromString(callId)
        UUID.fromString(recipientIdentityId)
        recipientDeviceId?.let(UUID::fromString)
        require(createdAt > 0 && expiresAt > createdAt) {
            "El intervalo temporal de la llamada no es válido."
        }
        val event = JSONObject()
            .put("type", type.wireValue)
            .put("protocol_version", CALL_PROTOCOL_VERSION)
            .put("call_id", callId)
            .put("event_id", UUID.randomUUID().toString())
            .put("recipient_identity_id", recipientIdentityId)
            .put("kind", kind.wireValue)
            .put("created_at", createdAt)
            .put("expires_at", expiresAt)
        recipientDeviceId?.let { event.put("recipient_device_id", it) }
        payload?.let { event.put("payload", it) }
        return socket?.send(event.toString()) ?: false
    }

    fun sendCallResponse(
        type: CallEventType,
        invite: CallSignal,
        payload: JSONObject? = null
    ): Boolean {
        require(
            type in setOf(
                CallEventType.RINGING,
                CallEventType.ACCEPT,
                CallEventType.REJECT,
                CallEventType.BUSY,
                CallEventType.OFFER,
                CallEventType.ANSWER,
                CallEventType.ICE_CANDIDATE,
                CallEventType.END,
                CallEventType.CANCEL,
                CallEventType.TERMINATION_ACK,
                CallEventType.TIMEOUT
            )
        ) { "El evento no es una respuesta válida para esta llamada." }
        return sendCallSignal(
            type = type,
            callId = invite.callId,
            recipientIdentityId = invite.senderIdentityId,
            recipientDeviceId = invite.senderDeviceId,
            kind = invite.kind,
            createdAt = invite.createdAt,
            expiresAt = invite.expiresAt,
            payload = payload
        )
    }

    fun markRead(
        messageId: String,
        senderIdentityId: String,
        senderDeviceId: String,
        operationId: String = messageId
    ): Boolean = socket?.send(
        JSONObject()
            .put("type", "read")
            .put("message_id", messageId)
            .put("operation_id", operationId)
            .put("sender_identity_id", senderIdentityId)
            .put("sender_device_id", senderDeviceId)
            .toString()
    ) ?: false

    fun deleteMessageForEveryone(
        messageId: String,
        conversationId: String,
        recipientIdentityId: String,
        clientCreatedAt: Long
    ): Boolean = socket?.send(
        JSONObject()
            .put("type", "delete_message")
            .put("message_id", messageId)
            .put("conversation_id", conversationId)
            .put("recipient_identity_id", recipientIdentityId)
            .put("client_created_at", clientCreatedAt)
            .toString()
    ) ?: false

    fun confirmMessageDeletion(
        messageId: String,
        senderIdentityId: String,
        clientCreatedAt: Long,
        deletedAt: Long,
        status: String,
        diagnostic: String? = null
    ): Boolean = socket?.send(
        JSONObject()
            .put("type", "confirm_message_deletion")
            .put("message_id", messageId)
            .put("sender_identity_id", senderIdentityId)
            .put("client_created_at", clientCreatedAt)
            .put("deleted_at", deletedAt)
            .put("status", status)
            .apply { diagnostic?.let { put("diagnostic", it) } }
            .toString()
    ) ?: false

    fun publishProfileAvatarPolicy(
        policy: ProfileAvatarPolicy,
        signature: ByteArray
    ): Boolean = sendProfileMetadata(
        JSONObject()
            .put("type", "profile_avatar_policy_update")
            .put("policy", ProfileAvatarProtocol.policyJson(policy))
            .put("signature", encodeSignature(signature))
    )

    fun publishProfileNameUpdate(
        username: String,
        recipientIdentityRefs: List<String>
    ): Boolean = sendProfileMetadata(
        JSONObject()
            .put("type", "profile_name_publish")
            .put("username", username)
            .put("recipient_identity_refs", JSONArray(recipientIdentityRefs))
    )

    fun publishContactNamesSnapshot(
        requestId: String,
        contacts: List<ContactNameEntry>
    ): Boolean {
        val encodedContacts = JSONArray()
        contacts.forEach { contact ->
            encodedContacts.put(
                JSONObject()
                    .put("contact_identity_id", contact.contactIdentityId)
                    .put("contact_identity_ref", contact.contactIdentityRef ?: JSONObject.NULL)
                    .put("local_name", contact.localName ?: JSONObject.NULL)
            )
        }
        return sendProfileMetadata(
            JSONObject()
                .put("type", "contact_names_sync_state")
                .put("request_id", requestId)
                .put("contacts", encodedContacts)
        )
    }

    fun publishProfileAvatar(manifest: ProfileAvatarManifest, signature: ByteArray): Boolean =
        sendProfileMetadata(
            JSONObject()
                .put("type", "profile_avatar_publish")
                .put("manifest", ProfileAvatarProtocol.manifestJson(manifest))
                .put("signature", encodeSignature(signature))
        )

    fun requestProfileAvatarSync(
        requestId: String,
        ownerIdentityRef: String,
        knownVersion: Long,
        knownManifestHash: String
    ): Boolean = sendProfileMetadata(
        JSONObject()
            .put("type", "profile_avatar_sync_request")
            .put("request_id", requestId)
            .put("owner_identity_ref", ownerIdentityRef)
            .put("known_version", knownVersion)
            .put("known_manifest_hash", knownManifestHash)
    )

    fun respondProfileAvatarSync(
        requestId: String,
        manifest: ProfileAvatarManifest,
        signature: ByteArray,
        imageBytes: ByteArray? = null
    ): Boolean {
        val event = JSONObject()
            .put("type", "profile_avatar_state")
            .put("request_id", requestId)
            .put("manifest", ProfileAvatarProtocol.manifestJson(manifest))
            .put("signature", encodeSignature(signature))
        imageBytes?.let {
            event.put(
                "image_bytes",
                java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(it)
            )
        }
        return sendProfileMetadata(event)
    }

    private fun sendProfileMetadata(event: JSONObject): Boolean = socket?.send(event.toString()) ?: false

    private suspend fun awaitSocket(
        serverUrl: String,
        accessToken: String,
        onInboundEvent: (RealtimeInboundEvent) -> Unit,
        onConnected: () -> Unit
    ): Boolean {
        val terminated = CompletableDeferred<Unit>()
        val opened = AtomicBoolean(false)
        val url = webSocketUrl(serverUrl)
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $accessToken")
            .header("Sec-WebSocket-Protocol", "jchat.v1")
            .build()
        val socket = httpClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                socket = webSocket
                opened.set(true)
                mutableStatus.value = RealtimePresenceStatus(
                    RealtimeConnectionState.CONNECTED,
                    "Handshake WebSocket aceptado: HTTP ${response.code}.",
                    buildString {
                        appendLine(diagnosticHeader(serverUrl, "WebSocket handshake"))
                        appendLine("websocket_url=$url")
                        appendLine("http_status=${response.code}")
                        appendLine("http_message=${sanitize(response.message)}")
                        appendLine(
                            "negotiated_protocol=${
                                sanitize(response.header("Sec-WebSocket-Protocol").orEmpty())
                            }"
                        )
                    }.trim()
                )
                Log.i(TAG, "Conexión Realtime establecida.")
                onConnected()
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val event = parseInboundEvent(text)
                if (event is RealtimeInboundEvent.Acknowledgment) {
                    completePendingAcknowledgment(pendingAcknowledgments, event)
                    if (
                        event.status == "delivered" ||
                        event.status.startsWith("rejected_") ||
                        event.status == "recipient_offline"
                    ) {
                        completePendingAcknowledgment(pendingDurableAcknowledgments, event)
                    }
                }
                event?.let(onInboundEvent)
            }

            private fun completePendingAcknowledgment(
                pendingAcknowledgments: ConcurrentHashMap<String, PendingAcknowledgment>,
                event: RealtimeInboundEvent.Acknowledgment
            ) {
                val pending = pendingAcknowledgments[event.operationId] ?: return
                if (!event.isForRecipient(pending.recipientIdentityId, pending.recipientDeviceId)) return
                if (pendingAcknowledgments.remove(event.operationId, pending)) {
                    pending.result.complete(event)
                }
            }

            override fun onMessage(webSocket: WebSocket, bytes: okio.ByteString) {
                onInboundEvent(RealtimeInboundEvent.BinaryFrame(bytes.toByteArray()))
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                val diagnostic = closeDiagnostic(serverUrl, url, code, reason)
                mutableStatus.value = RealtimePresenceStatus(
                    RealtimeConnectionState.UNAVAILABLE,
                    "WebSocket cerrándose: código=$code, razón=${sanitize(reason)}",
                    diagnostic
                )
                webSocket.close(code, reason)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (socket === webSocket) socket = null
                mutableStatus.value = RealtimePresenceStatus(
                    RealtimeConnectionState.UNAVAILABLE,
                    "WebSocket cerrado: código=$code, razón=${sanitize(reason)}",
                    closeDiagnostic(serverUrl, url, code, reason)
                )
                terminated.complete(Unit)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (socket === webSocket) socket = null
                val diagnostic = handshakeFailureDiagnostic(serverUrl, url, t, response)
                val message = response?.let { "Handshake HTTP ${it.code}: ${it.message}" }
                    ?: "${t.javaClass.name}: ${t.message.orEmpty()}"
                mutableStatus.value = RealtimePresenceStatus(
                    RealtimeConnectionState.UNAVAILABLE,
                    message,
                    diagnostic
                )
                terminated.completeExceptionally(
                    RealtimeFailureException(message, diagnostic, t)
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

    internal fun parseInboundEvent(text: String): RealtimeInboundEvent? = try {
        val event = JSONObject(text)
        when (event.getString("type")) {
            "error" -> RealtimeInboundEvent.Error(
                event.getString("code"),
                event.getString("message")
            )
            "delivery" -> RealtimeInboundEvent.Delivery(
                event.getString("message_id"),
                event.optString("operation_id").takeIf(String::isNotBlank)
                    ?: event.getString("message_id"),
                event.optString("conversation_id").takeIf(String::isNotBlank),
                event.getString("sender_identity_id"),
                event.getString("sender_device_id"),
                event.getString("encrypted_payload"),
                event.optLong("client_created_at").takeIf { event.has("client_created_at") },
                event.optLong("sender_sequence").takeIf { event.has("sender_sequence") },
                event.optLong("accepted_at", Instant.now().toEpochMilli())
            )
            "acknowledgment" -> RealtimeInboundEvent.Acknowledgment(
                event.getString("message_id"),
                event.optString("operation_id").takeIf(String::isNotBlank)
                    ?: event.getString("message_id"),
                event.optString("sender_identity_id"),
                event.optString("sender_device_id"),
                event.getString("recipient_identity_id"),
                event.getString("recipient_device_id"),
                event.getString("status"),
                event.optLong("accepted_at").takeIf { event.has("accepted_at") }
            )
            "read" -> RealtimeInboundEvent.Read(
                event.getString("message_id"),
                event.optString("operation_id").takeIf(String::isNotBlank)
                    ?: event.getString("message_id"),
                event.getString("sender_identity_id"),
                event.getString("sender_device_id"),
                event.optString("recipient_identity_id"),
                event.optString("recipient_device_id")
            )
            "message_deleted" -> RealtimeInboundEvent.MessageDeleted(
                event.getString("message_id"),
                event.getString("conversation_id"),
                event.getString("sender_identity_id"),
                event.getString("sender_device_id"),
                event.getString("recipient_identity_id"),
                event.getLong("client_created_at"),
                event.getLong("deleted_at")
            )
            "message_deletion_ack" -> RealtimeInboundEvent.MessageDeletionAcknowledgment(
                event.getString("message_id"),
                event.getString("status")
            )
            "message_deletion_confirmation" -> RealtimeInboundEvent.MessageDeletionConfirmation(
                event.getString("message_id"),
                event.getString("sender_identity_id"),
                event.getString("recipient_identity_id"),
                event.getLong("client_created_at"),
                event.getLong("deleted_at"),
                event.getString("status"),
                event.optString("diagnostic").takeIf(String::isNotBlank)
            )
            "recipient_online" -> RealtimeInboundEvent.RecipientOnline(
                event.getString("recipient_identity_id"),
                event.getString("recipient_device_id")
            )
            "file_transfer_offer", "file_transfer_resume" -> RealtimeInboundEvent.FileTransferOffer(
                transferId = event.getString("transfer_id"),
                conversationId = event.getString("conversation_id"),
                senderIdentityId = event.getString("sender_identity_id"),
                senderDeviceId = event.getString("sender_device_id"),
                recipientIdentityId = event.getString("recipient_identity_id"),
                recipientDeviceId = event.getString("recipient_device_id"),
                fileName = event.getString("file_name"),
                mimeType = event.getString("mime_type"),
                fileSize = event.getLong("file_size"),
                totalChunks = event.getInt("total_chunks"),
                chunkSize = event.getInt("chunk_size"),
                fileSha256 = event.getString("file_sha256"),
                clientCreatedAt = event.optLong("client_created_at")
                    .takeIf { event.has("client_created_at") },
                resume = event.getString("type") == "file_transfer_resume"
            )
            "file_transfer_status" -> RealtimeInboundEvent.FileTransferStatus(
                event.getString("transfer_id"),
                event.getString("status")
            )
            "file_transfer_accept" -> RealtimeInboundEvent.FileTransferAccept(
                event.getString("transfer_id"),
                event.getString("recipient_identity_id"),
                event.getString("recipient_device_id"),
                event.getJSONArray("received_chunks").let { chunks ->
                    (0 until chunks.length()).map(chunks::getInt)
                }
            )
            "file_chunk_ack" -> RealtimeInboundEvent.FileChunkAck(
                event.getString("transfer_id"),
                event.getString("recipient_identity_id"),
                event.getString("recipient_device_id"),
                event.getInt("chunk_index"),
                event.getString("chunk_sha256")
            )
            "file_transfer_complete" -> RealtimeInboundEvent.FileTransferComplete(
                event.getString("transfer_id"),
                event.getString("recipient_identity_id"),
                event.getString("recipient_device_id"),
                event.getString("file_sha256")
            )
            "file_transfer_cancel" -> RealtimeInboundEvent.FileTransferCancelled(
                event.getString("transfer_id")
            )
            "file_transfer_error" -> RealtimeInboundEvent.FileTransferError(
                event.getString("transfer_id"),
                event.getString("code"),
                event.getString("message")
            )
            "history_transfer_request" -> RealtimeInboundEvent.HistoryTransferRequest(
                event.getString("transfer_id").also(UUID::fromString),
                event.getString("sender_identity_id").also(UUID::fromString),
                event.getString("sender_device_id").also(UUID::fromString),
                event.getString("recipient_identity_id").also(UUID::fromString),
                event.getString("recipient_device_id").also(UUID::fromString),
                event.getString("signature")
            )
            "history_transfer_ack" -> RealtimeInboundEvent.HistoryTransferAck(
                event.getString("transfer_id").also(UUID::fromString),
                event.getString("snapshot_id").also(UUID::fromString),
                event.getString("block_id"),
                event.getString("operation_id"),
                event.getInt("block_index"),
                event.getString("block_hash"),
                event.getString("recipient_identity_id").also(UUID::fromString),
                event.getString("recipient_device_id").also(UUID::fromString),
                event.getString("signature")
            )
            "history_transfer_resume" -> RealtimeInboundEvent.HistoryTransferResume(
                event.getString("transfer_id").also(UUID::fromString),
                event.getString("snapshot_id").also(UUID::fromString),
                event.getJSONArray("received_blocks").let { blocks ->
                    (0 until blocks.length()).map(blocks::getInt)
                },
                event.getString("recipient_identity_id").also(UUID::fromString),
                event.getString("recipient_device_id").also(UUID::fromString),
                event.getString("signature")
            )
            "history_transfer_cancel" -> RealtimeInboundEvent.HistoryTransferCancel(
                event.getString("transfer_id").also(UUID::fromString),
                event.getString("reason"),
                event.getString("sender_identity_id").also(UUID::fromString),
                event.getString("sender_device_id").also(UUID::fromString),
                event.getString("recipient_identity_id").also(UUID::fromString),
                event.getString("recipient_device_id").also(UUID::fromString),
                event.getString("signature")
            )
            "history_transfer_complete" -> RealtimeInboundEvent.HistoryTransferComplete(
                event.getString("transfer_id").also(UUID::fromString),
                event.getString("snapshot_id").also(UUID::fromString),
                event.getString("snapshot_hash"),
                event.getString("recipient_identity_id").also(UUID::fromString),
                event.getString("recipient_device_id").also(UUID::fromString),
                event.getString("signature")
            )
            "profile_avatar_policy_update" -> RealtimeInboundEvent.ProfileAvatarPolicyUpdate(
                event.getString("owner_identity_id"),
                event.optString("owner_user_id").takeIf(String::isNotBlank),
                ProfileAvatarProtocol.parsePolicy(event.getJSONObject("policy")),
                event.getString("signature")
            )
            "profile_avatar_policy_result" -> RealtimeInboundEvent.ProfileAvatarPolicyResult(
                event.getString("status")
            )
            "profile_avatar_updated" -> RealtimeInboundEvent.ProfileAvatarUpdated(
                event.getString("owner_identity_id"),
                event.optString("owner_user_id").takeIf(String::isNotBlank),
                ProfileAvatarProtocol.parseManifest(event.getJSONObject("manifest")),
                event.getString("signature"),
                ProfileAvatarProtocol.parsePolicy(event.getJSONObject("policy")),
                event.getString("policy_signature")
            )
            "profile_avatar_result" -> RealtimeInboundEvent.ProfileAvatarResult(
                event.getString("request_id"),
                event.getString("status")
            )
            "profile_avatar_sync_request" -> RealtimeInboundEvent.ProfileAvatarSyncRequest(
                event.getString("request_id"),
                event.getString("requester_identity_ref"),
                event.getString("requester_identity_id"),
                event.getString("requester_device_id"),
                event.getLong("known_version"),
                event.getString("known_manifest_hash")
            )
            "profile_avatar_sync_status" -> RealtimeInboundEvent.ProfileAvatarSyncStatus(
                event.getString("request_id"),
                event.getString("status")
            )
            "profile_avatar_state" -> RealtimeInboundEvent.ProfileAvatarState(
                event.getString("request_id"),
                event.getString("owner_identity_id"),
                event.optString("owner_user_id").takeIf(String::isNotBlank),
                ProfileAvatarProtocol.parseManifest(event.getJSONObject("manifest")),
                event.getString("signature"),
                ProfileAvatarProtocol.parsePolicy(event.getJSONObject("policy")),
                event.getString("policy_signature"),
                event.optString("image_bytes").takeIf(String::isNotBlank)
            )
            "profile_name_updated" -> RealtimeInboundEvent.ProfileNameUpdated(
                event.getString("owner_identity_id"),
                event.getString("owner_user_id"),
                event.getString("owner_identity_ref"),
                event.getString("username"),
                event.getLong("updated_at")
            )
            "profile_name_update_result" -> RealtimeInboundEvent.ProfileNameUpdateResult(
                event.getString("status"),
                event.optInt("queued_recipients")
            )
            "contact_names_sync_request" -> RealtimeInboundEvent.ContactNamesSyncRequest(
                event.getString("request_id"),
                event.getString("requester_identity_id"),
                event.getString("requester_device_id")
            )
            "contact_names_sync_state" -> {
                val contacts = event.getJSONArray("contacts")
                require(contacts.length() <= 1_000) {
                    "La lista de nombres guardados excede el límite permitido."
                }
                RealtimeInboundEvent.ContactNamesSyncState(
                    requestId = event.getString("request_id").also(UUID::fromString),
                    ownerIdentityId = event.getString("owner_identity_id").also(UUID::fromString),
                    contacts = (0 until contacts.length()).map { index ->
                        val contact = contacts.getJSONObject(index)
                        val identityId = contact.getString("contact_identity_id")
                            .also(UUID::fromString)
                        val identityRef = if (contact.isNull("contact_identity_ref")) {
                            null
                        } else {
                            contact.getString("contact_identity_ref")
                        }
                        val localName = if (contact.isNull("local_name")) {
                            null
                        } else {
                            contact.getString("local_name").trim().also {
                                require(
                                    it.isNotBlank() &&
                                        it.length <= 120 &&
                                        it.none(Char::isISOControl)
                                ) { "Un nombre guardado recibido no es válido." }
                            }
                        }
                        ContactNameEntry(identityId, identityRef, localName)
                    }
                )
            }
            "call_invite",
            "call_ringing",
            "call_accept",
            "call_reject",
            "call_busy",
            "call_offer",
            "call_answer",
            "ice_candidate",
            "call_end",
            "call_cancel",
            "call_termination_ack",
            "call_timeout",
            "call_connected",
            "call_invitation_cancelled" -> {
                val type = CallEventType.fromWire(event.getString("type"))
                val protocolVersion = event.getInt("protocol_version")
                require(protocolVersion == CALL_PROTOCOL_VERSION) {
                    "Versión del protocolo de llamadas no admitida."
                }
                val payload = if (event.has("payload") && !event.isNull("payload")) {
                    event.get("payload") as? JSONObject
                        ?: throw IllegalArgumentException("Payload de llamada no válido.")
                } else {
                    null
                }
                val signal = CallSignal(
                    type = type,
                    protocolVersion = protocolVersion,
                    callId = event.getString("call_id").also(UUID::fromString),
                    eventId = event.getString("event_id").also(UUID::fromString),
                    senderIdentityId = event.getString("sender_identity_id")
                        .also(UUID::fromString),
                    senderDeviceId = event.getString("sender_device_id")
                        .also(UUID::fromString),
                    recipientIdentityId = event.getString("recipient_identity_id")
                        .also(UUID::fromString),
                    recipientDeviceId = event.optString("recipient_device_id")
                        .takeIf(String::isNotBlank)
                        ?.also(UUID::fromString),
                    kind = CallKind.fromWire(event.getString("kind")),
                    createdAt = event.getLong("created_at"),
                    expiresAt = event.getLong("expires_at"),
                    payload = payload
                )
                require(signal.createdAt > 0 && signal.expiresAt > signal.createdAt) {
                    "Fechas del evento de llamada no válidas."
                }
                RealtimeInboundEvent.CallEvent(signal)
            }
            else -> null
        }
    } catch (exception: Exception) {
        Log.w(TAG, "Se ignoró un evento Realtime inválido.", exception)
        null
    }

    private fun encodeSignature(signature: ByteArray): String =
        java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(signature)

    private fun diagnosticHeader(serverUrl: String, step: String): String = buildString {
        appendLine("captured_at_utc=${Instant.now()}")
        appendLine("server_origin=$serverUrl")
        append("step=$step")
    }

    private fun failureDiagnostic(serverUrl: String, step: String, exception: Exception): String =
        buildString {
            appendLine(diagnosticHeader(serverUrl, step))
            appendLine("exception_class=${exception.javaClass.name}")
            appendLine("exception_message=${sanitize(exception.message.orEmpty())}")
            if (exception is JChatApiException) {
                appendLine("http_status=${exception.statusCode}")
                appendLine("http_method=${exception.method}")
                appendLine("http_path=${exception.path}")
                appendLine("response_body=${sanitize(exception.responseBody.take(MAX_DIAGNOSTIC_BODY_CHARS))}")
            }
            append("stack_trace=${sanitize(Log.getStackTraceString(exception).take(MAX_STACK_TRACE_CHARS))}")
        }

    private fun handshakeFailureDiagnostic(
        serverUrl: String,
        url: String,
        throwable: Throwable,
        response: Response?
    ): String = buildString {
        appendLine(diagnosticHeader(serverUrl, "WebSocket handshake"))
        appendLine("websocket_url=$url")
        appendLine("http_status=${response?.code ?: "no_response"}")
        appendLine("http_message=${sanitize(response?.message.orEmpty())}")
        appendLine(
            "response_body=${
                sanitize(responseBody(response).take(MAX_DIAGNOSTIC_BODY_CHARS))
            }"
        )
        appendLine("exception_class=${throwable.javaClass.name}")
        appendLine("exception_message=${sanitize(throwable.message.orEmpty())}")
        append("stack_trace=${sanitize(Log.getStackTraceString(throwable).take(MAX_STACK_TRACE_CHARS))}")
    }

    private fun closeDiagnostic(serverUrl: String, url: String, code: Int, reason: String): String =
        buildString {
            appendLine(diagnosticHeader(serverUrl, "WebSocket closed"))
            appendLine("websocket_url=$url")
            appendLine("close_code=$code")
            append("close_reason=${sanitize(reason)}")
        }

    private fun responseBody(response: Response?): String {
        if (response == null) return ""
        return try {
            response.peekBody(MAX_DIAGNOSTIC_BODY_BYTES).string()
        } catch (exception: IOException) {
            "response_body_read_error=${exception.javaClass.name}:${sanitize(exception.message.orEmpty())}"
        }
    }

    private fun sanitize(value: String): String = value
        .replace(BEARER_TOKEN_REGEX, "$1<redacted>")
        .replace(JSON_SECRET_REGEX, "$1<redacted>$2")
        .replace(KEY_VALUE_SECRET_REGEX, "$1$2<redacted>")

    internal fun webSocketUrl(serverUrl: String): String {
        val base = URI(ServerConfigStore.normalizeServerUrl(serverUrl))
        val scheme = when (base.scheme.lowercase()) {
            "http" -> "ws"
            "https" -> "wss"
            else -> throw IllegalArgumentException("El servidor debe usar HTTP o HTTPS.")
        }
        return URI(scheme, base.rawAuthority, "/ws", null, null).toASCIIString()
    }

    private class RealtimeFailureException(
        message: String,
        val diagnostic: String,
        cause: Throwable
    ) : IllegalStateException(message, cause)

    private companion object {
        const val TAG = "JChatRealtime"
        const val ACKNOWLEDGMENT_TIMEOUT_MILLIS = 10_000L
        const val DURABLE_ACKNOWLEDGMENT_TIMEOUT_MILLIS = 20_000L
        const val RECOVERY_CONNECTION_TIMEOUT_MILLIS = 10_000L
        const val RECOVERY_DRAIN_TIMEOUT_MILLIS = 5_000L
        const val INITIAL_RETRY_DELAY_MILLIS = 1_000L
        const val MAX_RETRY_DELAY_MILLIS = 30_000L
        const val STABLE_CONNECTION_MILLIS = 60_000L
        const val RETRY_JITTER_MIN_PERCENT = 80L
        const val RECOVERY_OWNER_WAIT_MILLIS = 250L
        const val MAX_DIAGNOSTIC_BODY_BYTES = 4_096L
        const val MAX_DIAGNOSTIC_BODY_CHARS = 4_096
        const val MAX_STACK_TRACE_CHARS = 6_000
        val BEARER_TOKEN_REGEX = Regex("(?i)(bearer\\s+)[A-Za-z0-9._~+/=-]+")
        val JSON_SECRET_REGEX = Regex(
            """(?i)("(?:accessToken|access_token|refreshToken|refresh_token|id_token|token|authorization|jwt|secret|password|api_key|client_secret|private_key)"\s*:\s*")[^"]*(")"""
        )
        val KEY_VALUE_SECRET_REGEX = Regex(
            """(?i)\b(access[_-]?token|refresh[_-]?token|id[_-]?token|token|authorization|jwt|secret|password|api[_-]?key|client[_-]?secret|private[_-]?key)\b(\s*[:=]\s*)(?:"[^"]*"|'[^']*'|[^\s&,;]+)"""
        )
    }
}
