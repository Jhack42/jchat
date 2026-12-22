package com.example.jchat.core.navigation

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import android.util.Log
import com.example.jchat.JChatApplication
import com.example.jchat.data.local.LocalConversation
import com.example.jchat.data.local.LocalCallLog
import com.example.jchat.data.local.LocalFileTransfer
import com.example.jchat.data.local.AudioTransferMode
import com.example.jchat.data.local.VideoCompressionMode
import com.example.jchat.data.local.LocalMessage
import com.example.jchat.data.local.StoredImageAttachment
import com.example.jchat.data.local.ChatMessagePayload
import com.example.jchat.data.local.ConversationSettings
import com.example.jchat.data.local.StoredDeviceKey
import com.example.jchat.data.local.StoredProfileAvatarMetadata
import com.example.jchat.data.local.LocalSticker
import com.example.jchat.data.local.LocalGif
import com.example.jchat.data.local.StickerImage
import com.example.jchat.data.local.GifImage
import com.example.jchat.data.local.StoredMessageSticker
import com.example.jchat.data.local.StoredMessageGif
import com.example.jchat.data.local.SqlCipherChatStore
import com.example.jchat.data.local.HistorySnapshot
import com.example.jchat.data.local.toTransferBytes
import com.example.jchat.data.local.LocalHistoryTransfer
import com.example.jchat.data.local.LocalHistoryTransferBlock
import com.example.jchat.data.local.CallAccessRule
import com.example.jchat.data.call.CallSignalingClient
import com.example.jchat.data.push.CallNotificationPublisher
import com.example.jchat.data.push.IncomingCallPush
import com.example.jchat.data.auth.JChatApi
import com.example.jchat.data.auth.IdentityProtocol
import com.example.jchat.data.auth.IdentityKeyService
import com.example.jchat.data.auth.RemoteIdentityStatus
import com.example.jchat.data.auth.RealtimeMessagePolicy
import com.example.jchat.data.auth.ServerConfigStore
import com.example.jchat.data.realtime.RealtimeInboundEvent
import com.example.jchat.data.realtime.RealtimeConnectionState
import com.example.jchat.data.realtime.RealtimePresenceClient
import com.example.jchat.data.realtime.RealtimeSendResult
import com.example.jchat.data.realtime.ContactNameEntry
import com.example.jchat.data.realtime.CallEventType
import com.example.jchat.data.realtime.CallKind
import com.example.jchat.data.realtime.CallSignal
import com.example.jchat.data.realtime.FileTransferProtocol
import com.example.jchat.data.realtime.HistoryTransferProtocol
import com.example.jchat.data.realtime.ProfileAvatarManifest
import com.example.jchat.data.realtime.ProfileAvatarPolicy
import com.example.jchat.data.realtime.ProfileAvatarProtocol
import com.example.jchat.data.media.LocalProfileImageMetadata
import com.example.jchat.data.media.LocalProfilePhotoStore
import com.example.jchat.data.media.PrivateMediaFileManager
import com.example.jchat.data.media.FileTransferFiles
import com.example.jchat.data.media.GifImageProcessor
import com.example.jchat.data.media.StickerImageProcessor
import com.example.jchat.data.media.VideoCompressionProcessor
import com.example.jchat.data.media.Mp3AudioMetadata
import com.example.jchat.data.media.Mp3TransferProcessor
import com.example.jchat.data.push.ChatNotificationPublisher
import com.example.jchat.data.push.NotificationDiagnosticStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.time.Instant
import org.json.JSONObject
import org.json.JSONArray
import java.io.IOException

data class MessageDeletionDiagnostic(
    val messageId: String,
    val peerIdentityId: String?,
    val status: String,
    val detail: String,
    val updatedAt: Long
)

data class FileTransferDiagnostic(
    val transferId: String,
    val conversationId: String?,
    val fileName: String,
    val mimeType: String?,
    val sizeBytes: Long?,
    val audioSizeBytes: Long?,
    val direction: String,
    val state: String,
    val stage: String,
    val detail: String,
    val updatedAt: Long,
    val remoteIdentityId: String?,
    val remoteDeviceId: String?,
    val acknowledgedChunks: Int?,
    val totalChunks: Int?,
    val chunkSize: Int?,
    val recentEvents: List<String>,
    val realtimeState: String?,
    val realtimeDiagnostic: String?
) {
    fun clipboardText(): String = buildString {
        appendLine("JChat file transfer diagnostic")
        appendLine("captured_at=${Instant.ofEpochMilli(updatedAt)}")
        appendLine("transfer_id=$transferId")
        appendLine("conversation_id=${conversationId ?: "unknown"}")
        appendLine("file_name=$fileName")
        appendLine("mime_type=${mimeType ?: "unknown"}")
        appendLine("size_bytes=${sizeBytes ?: "unknown"}")
        audioSizeBytes?.let { appendLine("original_audio_size_bytes=$it") }
        appendLine("direction=$direction")
        appendLine("state=$state")
        appendLine("stage=$stage")
        appendLine("progress_chunks=${acknowledgedChunks ?: 0}/${totalChunks ?: "unknown"}")
        chunkSize?.let { appendLine("chunk_size_bytes=$it") }
        appendLine("recipient_identity_id=${remoteIdentityId ?: "unknown"}")
        appendLine("recipient_device_id=${remoteDeviceId ?: "unknown"}")
        appendLine("detail=$detail")
        appendLine("recent_events:")
        recentEvents.forEach { appendLine(it) }
        realtimeState?.let { appendLine("realtime_state=$it") }
        realtimeDiagnostic?.let {
            appendLine("realtime_diagnostic:")
            appendLine(it)
        }
    }.trim()
}

internal fun isAcceptableFileTransferAcceptState(state: String): Boolean =
    state in setOf("PENDING", "OFFERED", "SENDING", "WAITING_COMPLETION")

private data class PendingMessageDeletion(
    val conversationId: String,
    val peerIdentityId: String,
    val clientCreatedAt: Long,
    @Volatile var deletedAt: Long? = null
)

private data class CallRuleScope(
    val serverOrigin: String,
    val localAccountId: String,
    val ownerIdentityId: String,
    val peerIdentityId: String
)

class AppViewModel : ViewModel(), CallSignalingClient {
    private val callEventScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile
    private var callSessionRetained = false
    @Volatile
    private var viewModelWasCleared = false
    private var chatStore: SqlCipherChatStore? = null
    private var appContext: Context? = null
    private var localProfilePhotoStore: LocalProfilePhotoStore? = null
    private var mediaFileManager: PrivateMediaFileManager? = null
    private var fileTransferFiles: FileTransferFiles? = null
    private var activeAccountId: String? = null
    private val _darkTheme = MutableStateFlow<Boolean?>(true)
    val darkTheme: StateFlow<Boolean?> = _darkTheme.asStateFlow()
    private val _dynamicColors = MutableStateFlow(false)
    val dynamicColors: StateFlow<Boolean> = _dynamicColors.asStateFlow()
    private val _conversations = MutableStateFlow<List<LocalConversation>>(emptyList())
    val conversations: StateFlow<List<LocalConversation>> = _conversations.asStateFlow()
    private val _messages = MutableStateFlow<List<LocalMessage>>(emptyList())
    val messages: StateFlow<List<LocalMessage>> = _messages.asStateFlow()
    private val _callLogs = MutableStateFlow<List<LocalCallLog>>(emptyList())
    val callLogs: StateFlow<List<LocalCallLog>> = _callLogs.asStateFlow()
    private val _fileTransfers = MutableStateFlow<List<LocalFileTransfer>>(emptyList())
    val fileTransfers: StateFlow<List<LocalFileTransfer>> = _fileTransfers.asStateFlow()
    private val _fileTransferProgress = MutableStateFlow<Map<String, Int>>(emptyMap())
    val fileTransferProgress: StateFlow<Map<String, Int>> = _fileTransferProgress.asStateFlow()
    private val _fileTransferDiagnostics = MutableStateFlow<List<FileTransferDiagnostic>>(emptyList())
    val fileTransferDiagnostics: StateFlow<List<FileTransferDiagnostic>> =
        _fileTransferDiagnostics.asStateFlow()
    private val profileAvatarDiagnosticLock = Any()
    private val profileAvatarDiagnosticEvents = mutableListOf<String>()
    private var profileAvatarDiagnosticOwnerIdentityRef: String? = null
    private val pendingProfileAvatarRequests = ConcurrentHashMap<String, String>()
    private val onlineRecipients = ConcurrentHashMap.newKeySet<String>()
    private val inFlightFileChunks = ConcurrentHashMap<String, MutableSet<Int>>()
    private val acknowledgedFileChunks = ConcurrentHashMap<String, MutableSet<Int>>()
    private val nextFileChunkIndex = ConcurrentHashMap<String, Int>()
    private val fileTransferSendMutex = Mutex()
    private val historyTransferSendMutex = Mutex()
    private val inFlightHistoryBlocks = ConcurrentHashMap<String, Long>()
    private val historyBlockAttempts = ConcurrentHashMap<String, Int>()
    private val readyHistoryTransfers = ConcurrentHashMap.newKeySet<String>()
    private var historyTransferRetryJob: Job? = null
    private val webHistorySyncJobs = ConcurrentHashMap<String, Job>()
    private val _historyTransferStatus = MutableStateFlow<String?>(null)
    val historyTransferStatus: StateFlow<String?> = _historyTransferStatus.asStateFlow()
    private val _historyTransferDiagnostics = MutableStateFlow<List<String>>(emptyList())
    val historyTransferDiagnostics: StateFlow<List<String>> =
        _historyTransferDiagnostics.asStateFlow()
    private val historyTransferDiagnosticsLock = Any()
    private val _messageSendError = MutableStateFlow<String?>(null)
    val messageSendError: StateFlow<String?> = _messageSendError.asStateFlow()
    private val _messageDeletionError = MutableStateFlow<String?>(null)
    val messageDeletionError: StateFlow<String?> = _messageDeletionError.asStateFlow()
    private val _messageDeletionDiagnostics =
        MutableStateFlow<List<MessageDeletionDiagnostic>>(emptyList())
    val messageDeletionDiagnostics: StateFlow<List<MessageDeletionDiagnostic>> =
        _messageDeletionDiagnostics.asStateFlow()
    private val pendingMessageDeletions = ConcurrentHashMap<String, PendingMessageDeletion>()
    private val earlyMessageDeletionConfirmations =
        ConcurrentHashMap<String, RealtimeInboundEvent.MessageDeletionConfirmation>()
    private val _localStickers = MutableStateFlow<List<LocalSticker>>(emptyList())
    val localStickers: StateFlow<List<LocalSticker>> = _localStickers.asStateFlow()
    private val _stickerLibraryError = MutableStateFlow<String?>(null)
    val stickerLibraryError: StateFlow<String?> = _stickerLibraryError.asStateFlow()
    private val _localGifs = MutableStateFlow<List<LocalGif>>(emptyList())
    val localGifs: StateFlow<List<LocalGif>> = _localGifs.asStateFlow()
    private val _gifLibraryError = MutableStateFlow<String?>(null)
    val gifLibraryError: StateFlow<String?> = _gifLibraryError.asStateFlow()
    private val _conversationSettingsError = MutableStateFlow<String?>(null)
    val conversationSettingsError: StateFlow<String?> = _conversationSettingsError.asStateFlow()
    private val _profilePhotoRevision = MutableStateFlow(0)
    val profilePhotoRevision: StateFlow<Int> = _profilePhotoRevision.asStateFlow()
    private var messagesJob: Job? = null
    private var realtimeClient: RealtimePresenceClient? = null
    private var realtimeServerUrl: String? = null
    private var realtimeSessionToken: String? = null
    private var onRealtimeSessionTokenUpdated: ((String) -> Unit)? = null
    private var realtimeRemoteUserId: String? = null
    private var localIdentityId: String? = null
    private var localDeviceId: String? = null
    private var localIdentityRef: String? = null
    private var activeConversationId: String? = null
    private var activeStickerConversationId: String? = null
    private var activeGifConversationId: String? = null
    private var messagesRevision = 0L
    private val _realtimeMessagePolicy = MutableStateFlow<RealtimeMessagePolicy?>(null)
    val realtimeMessagePolicy: StateFlow<RealtimeMessagePolicy?> =
        _realtimeMessagePolicy.asStateFlow()
    private val _activeCallSignal = MutableStateFlow<CallSignal?>(null)
    val activeCallSignal: StateFlow<CallSignal?> = _activeCallSignal.asStateFlow()
    private val _callSignals = MutableSharedFlow<CallSignal>(extraBufferCapacity = 16)
    val callSignals: SharedFlow<CallSignal> = _callSignals.asSharedFlow()
    private val _callErrors =
        MutableSharedFlow<RealtimeInboundEvent.Error>(extraBufferCapacity = 16)
    val callErrors: SharedFlow<RealtimeInboundEvent.Error> = _callErrors.asSharedFlow()
    private val _profileNameUpdates =
        MutableSharedFlow<RealtimeInboundEvent.ProfileNameUpdated>(extraBufferCapacity = 16)
    val profileNameUpdates: SharedFlow<RealtimeInboundEvent.ProfileNameUpdated> =
        _profileNameUpdates.asSharedFlow()

    fun attachLocalStore(
        store: SqlCipherChatStore,
        accountId: String?,
        profilePhotoStore: LocalProfilePhotoStore,
        mediaFiles: PrivateMediaFileManager,
        context: Context
    ) {
        appContext = context.applicationContext
        localProfilePhotoStore = profilePhotoStore
        mediaFileManager = mediaFiles
        fileTransferFiles = FileTransferFiles(context.applicationContext.filesDir)
        if (chatStore === store && activeAccountId == accountId) return
        if (activeAccountId != accountId) {
            _activeCallSignal.value = null
            _messages.value = emptyList()
            _callLogs.value = emptyList()
            _fileTransfers.value = emptyList()
            _fileTransferProgress.value = emptyMap()
            _fileTransferDiagnostics.value = emptyList()
            onlineRecipients.clear()
            inFlightFileChunks.clear()
            acknowledgedFileChunks.clear()
            nextFileChunkIndex.clear()
            _messageDeletionDiagnostics.value = emptyList()
            pendingMessageDeletions.clear()
            earlyMessageDeletionConfirmations.clear()
            _localStickers.value = emptyList()
            _localGifs.value = emptyList()
            activeStickerConversationId = null
            activeGifConversationId = null
        }
        chatStore = store
        activeAccountId = accountId
        refreshConversations()
    }

    fun setActiveAccount(accountId: String) {
        if (activeAccountId == accountId) return
        activeAccountId = accountId
        _activeCallSignal.value = null
        _messages.value = emptyList()
        _callLogs.value = emptyList()
        _fileTransfers.value = emptyList()
        _fileTransferProgress.value = emptyMap()
        onlineRecipients.clear()
        inFlightFileChunks.clear()
        acknowledgedFileChunks.clear()
        nextFileChunkIndex.clear()
        _localStickers.value = emptyList()
        _localGifs.value = emptyList()
        activeStickerConversationId = null
        activeGifConversationId = null
        refreshConversations()
    }

    suspend fun callAccessRuleForConversation(conversationId: String): CallAccessRule? =
        withContext(Dispatchers.IO) {
            val scope = resolveCallRuleScope(conversationId)
            requireNotNull(chatStore).callAccessRule(
                scope.serverOrigin,
                scope.localAccountId,
                scope.ownerIdentityId,
                scope.peerIdentityId
            )
        }

    suspend fun authorizeCallsForConversation(conversationId: String) {
        withContext(Dispatchers.IO) {
            val scope = resolveCallRuleScope(conversationId)
            requireNotNull(chatStore).authorizeCallPeer(
                scope.serverOrigin,
                scope.localAccountId,
                scope.ownerIdentityId,
                scope.peerIdentityId
            )
        }
    }

    suspend fun revokeCallPermissionForConversation(conversationId: String) {
        withContext(Dispatchers.IO) {
            val scope = resolveCallRuleScope(conversationId)
            requireNotNull(chatStore).revokeCallPermission(
                scope.serverOrigin,
                scope.localAccountId,
                scope.ownerIdentityId,
                scope.peerIdentityId
            )
        }
    }

    suspend fun blockCallsForConversation(conversationId: String) {
        withContext(Dispatchers.IO) {
            val scope = resolveCallRuleScope(conversationId)
            requireNotNull(chatStore).blockCallPeer(
                scope.serverOrigin,
                scope.localAccountId,
                scope.ownerIdentityId,
                scope.peerIdentityId
            )
        }
    }

    suspend fun unblockCallsForConversation(conversationId: String) {
        withContext(Dispatchers.IO) {
            val scope = resolveCallRuleScope(conversationId)
            requireNotNull(chatStore).unblockCallPeer(
                scope.serverOrigin,
                scope.localAccountId,
                scope.ownerIdentityId,
                scope.peerIdentityId
            )
        }
    }

    override suspend fun startVoiceCall(conversationId: String): CallSignal {
        val accountId = requireNotNull(activeAccountId) { "No hay una cuenta activa." }
        ensureLocalRealtimeIdentity()
        check(_activeCallSignal.value == null) { "Ya hay una llamada en curso." }
        val conversation = withContext(Dispatchers.IO) {
            requireNotNull(chatStore).conversations(accountId)
                .firstOrNull { it.id == conversationId }
        } ?: error("No se encontró la conversación local.")
        require(!conversation.group) { "Las llamadas solo están disponibles en chats directos." }
        val conversationServer = withContext(Dispatchers.IO) {
            requireNotNull(chatStore).conversationServerOrigin(conversationId, accountId)
        }
        check(
            ServerConfigStore.normalizeServerUrl(conversationServer) ==
                ServerConfigStore.normalizeServerUrl(
                    requireNotNull(realtimeServerUrl) {
                        "No hay un servidor Realtime activo."
                    }
                )
        ) { "La conversación pertenece a otro servidor." }
        val peerIdentityId = requireNotNull(conversation.peerIdentityId) {
            "El contacto no tiene una identidad Realtime asociada."
        }
        UUID.fromString(peerIdentityId)
        val senderIdentityId = requireNotNull(localIdentityId) {
            "La cuenta no tiene una identidad Realtime activa."
        }
        val senderDeviceId = requireNotNull(localDeviceId) {
            "La cuenta no tiene un dispositivo Realtime activo."
        }
        val client = requireNotNull(realtimeClient) {
            "La conexión Realtime no está disponible."
        }
        val createdAt = System.currentTimeMillis()
        val invite = CallSignal(
            type = CallEventType.INVITE,
            protocolVersion = com.example.jchat.data.realtime.CALL_PROTOCOL_VERSION,
            callId = UUID.randomUUID().toString(),
            eventId = UUID.randomUUID().toString(),
            senderIdentityId = senderIdentityId,
            senderDeviceId = senderDeviceId,
            recipientIdentityId = peerIdentityId,
            recipientDeviceId = null,
            kind = CallKind.VOICE,
            createdAt = createdAt,
            expiresAt = createdAt + 30_000,
            payload = null
        )
        _activeCallSignal.value = invite
        _callSignals.tryEmit(invite)
        check(
            client.sendCallSignal(
                type = CallEventType.INVITE,
                callId = invite.callId,
                recipientIdentityId = peerIdentityId,
                recipientDeviceId = null,
                kind = invite.kind,
                createdAt = invite.createdAt,
                expiresAt = invite.expiresAt
            )
        ) {
            clearActiveCall(invite.callId)
            throw IllegalStateException("No se pudo enviar la invitación de llamada.")
        }
        return invite
    }

    override fun isIncomingCall(signal: CallSignal): Boolean =
        signal.recipientIdentityId == localIdentityId &&
            signal.recipientDeviceId == localDeviceId

    override fun sendCallEvent(
        type: CallEventType,
        context: CallSignal,
        payload: JSONObject?
    ): Boolean {
        val localSender = context.senderIdentityId == localIdentityId &&
            context.senderDeviceId == localDeviceId
        val recipientIdentityId = if (localSender) {
            context.recipientIdentityId
        } else {
            context.senderIdentityId
        }
        val recipientDeviceId = if (localSender) {
            context.recipientDeviceId
        } else {
            context.senderDeviceId
        }
        return realtimeClient?.sendCallSignal(
            type = type,
            callId = context.callId,
            recipientIdentityId = recipientIdentityId,
            recipientDeviceId = recipientDeviceId,
            kind = context.kind,
            createdAt = context.createdAt,
            expiresAt = context.expiresAt,
            payload = payload
        ) ?: false
    }

    override fun clearActiveCall(callId: String) {
        if (_activeCallSignal.value?.callId == callId) {
            _activeCallSignal.value = null
        }
    }

    private suspend fun resolveCallRuleScope(conversationId: String): CallRuleScope {
        val store = requireNotNull(chatStore) { "El almacenamiento local no está disponible." }
        val accountId = requireNotNull(activeAccountId) { "No hay una cuenta activa." }
        ensureLocalRealtimeIdentity()
        check(activeAccountId == accountId) { "La cuenta activa cambió." }
        val conversation = store.conversations(accountId)
            .firstOrNull { it.id == conversationId }
            ?: error("No se encontró la conversación local.")
        require(!conversation.group) { "Las reglas de llamadas solo aplican a chats directos." }
        return CallRuleScope(
            serverOrigin = store.conversationServerOrigin(conversationId, accountId),
            localAccountId = accountId,
            ownerIdentityId = requireNotNull(localIdentityId) {
                "La cuenta no tiene una identidad Realtime activa."
            },
            peerIdentityId = requireNotNull(conversation.peerIdentityId) {
                "El contacto no tiene una identidad Realtime asociada."
            }
        )
    }

    fun setDarkTheme(enabled: Boolean?) { _darkTheme.value = enabled }
    fun setDynamicColors(enabled: Boolean) { _dynamicColors.value = enabled }

    fun refreshConversations() {
        val accountId = activeAccountId ?: run {
            _conversations.value = emptyList()
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val store = requireNotNull(chatStore)
            purgeSelfConversations(store, accountId)
            val conversations = visibleConversations(store, accountId)
            if (activeAccountId == accountId) _conversations.value = conversations
        }
    }

    private fun visibleConversations(
        store: SqlCipherChatStore,
        accountId: String
    ) = store.conversations(accountId).filterNot { conversation ->
        !localIdentityId.isNullOrBlank() && conversation.peerIdentityId == localIdentityId
    }

    private fun purgeSelfConversations(store: SqlCipherChatStore, accountId: String) {
        val identityId = localIdentityId?.takeIf(String::isNotBlank) ?: return
        val deletedConversationIds = store.deleteSelfConversations(accountId, identityId)
        if (deletedConversationIds.isEmpty() || activeAccountId != accountId) return
        if (activeConversationId?.let(deletedConversationIds::contains) == true) {
            messagesRevision += 1
            messagesJob?.cancel()
            activeConversationId = null
            _messages.value = emptyList()
        }
        _conversations.value = visibleConversations(store, accountId)
    }

    suspend fun startDirectConversation(
        serverOrigin: String,
        localAccountId: String,
        remoteUserId: String,
        title: String,
        email: String,
        username: String = ""
    ): String {
        require(activeAccountId == localAccountId) { "La cuenta activa cambió." }
        val store = checkNotNull(chatStore) { "El almacenamiento local no está listo." }
        ensureLocalRealtimeIdentity()
        val route = ensureRealtimeRouteForUser(serverOrigin, remoteUserId)
        val conversationId = withContext(Dispatchers.IO) {
            if (!localIdentityRef.isNullOrBlank() && !route?.identityRef.isNullOrBlank()) {
                store.migrateLegacyDirectConversations(
                    serverOrigin,
                    localAccountId,
                    remoteUserId,
                    localIdentityRef.orEmpty(),
                    route?.identityRef.orEmpty()
                ).forEach { issue ->
                    Log.w(
                        TAG,
                        "CONVERSATION_MIGRATION_SKIPPED conversation_id=${issue.conversationId} " +
                            "reason=${issue.reason}"
                    )
                }
            }
            val id = store.startDirectConversation(
                serverOrigin = serverOrigin,
                remoteUserId = remoteUserId,
                title = title,
                localAccountId = localAccountId,
                peerIdentityId = route?.identityId,
                peerDeviceId = route?.deviceId,
                peerIdentityRef = route?.identityRef,
                localIdentityRef = localIdentityRef
            )
            store.saveContactProfile(
                localAccountId = localAccountId,
                serverOrigin = serverOrigin,
                remoteUserId = remoteUserId,
                username = username,
                email = email
            )
            if (route?.identityRef != null && !localIdentityRef.isNullOrBlank()) {
                store.saveContact(
                    identityRef = route.identityRef,
                    serverOrigin = serverOrigin,
                    remoteUserId = remoteUserId,
                    email = email,
                    displayName = title
                )
                store.saveProfileAvatarContact(
                    ownerIdentityRef = requireNotNull(localIdentityRef),
                    contactIdentityRef = route.identityRef,
                    serverOrigin = serverOrigin,
                    remoteUserId = remoteUserId,
                    displayName = title
                )
            }
            id
        }
        val conversations = withContext(Dispatchers.IO) {
            visibleConversations(store, localAccountId)
        }
        if (activeAccountId == localAccountId) _conversations.value = conversations
        return conversationId
    }

    suspend fun saveLocalContactName(
        conversationId: String,
        serverOrigin: String,
        localName: String?
    ) {
        val normalizedLocalName = localName?.trim()?.takeIf(String::isNotBlank)
        require(
            normalizedLocalName == null ||
                (normalizedLocalName.length <= 120 && normalizedLocalName.none(Char::isISOControl))
        ) { "El nombre guardado debe tener hasta 120 caracteres y no incluir controles." }
        val accountId = activeAccountId
            ?: error("No hay una cuenta activa para guardar el contacto.")
        val store = requireNotNull(chatStore) { "El almacenamiento local no está listo." }
        val updatedConversations = withContext(Dispatchers.IO) {
            val conversation = store.conversations(accountId)
                .firstOrNull { it.id == conversationId }
                ?: error("No se encontró la conversación local.")
            require(!conversation.group) { "Solo se puede guardar el nombre de un contacto individual." }
            val remoteUserId = conversation.remoteUserId
                ?: error("La conversación no tiene un usuario remoto asociado.")
            store.saveLocalContactName(
                localAccountId = accountId,
                serverOrigin = serverOrigin,
                remoteUserId = remoteUserId,
                localName = normalizedLocalName
            )
            visibleConversations(store, accountId)
        }
        if (activeAccountId == accountId) _conversations.value = updatedConversations
        if (!publishLocalContactNamesSnapshot(UUID.randomUUID().toString())) {
            Log.w(TAG, "El nombre local del contacto se guardó, pero no se sincronizó por Realtime.")
        }
    }

    fun loadMessages(conversationId: String) {
        activeConversationId = conversationId
        _messages.value = emptyList()
        _callLogs.value = emptyList()
        _messageDeletionError.value = null
        messagesJob?.cancel()
        val revision = messagesRevision
        messagesJob = viewModelScope.launch(Dispatchers.IO) {
            val loaded = requireNotNull(chatStore).messages(conversationId)
            if (activeConversationId == conversationId && messagesRevision == revision) {
                _messages.value = loaded
            }
        }
    }

    fun loadCallLogs(conversationId: String) {
        val accountId = activeAccountId ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val logs = requireNotNull(chatStore).callLogs(conversationId, accountId)
            if (activeConversationId == conversationId && activeAccountId == accountId) {
                _callLogs.value = logs
            }
        }
    }

    fun recordMissedCall(signal: CallSignal, diagnostic: String) {
        val accountId = activeAccountId ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val store = requireNotNull(chatStore)
            val conversation = store.conversations(accountId).firstOrNull {
                !it.group && it.peerIdentityId == signal.senderIdentityId
            }
            if (conversation == null) {
                Log.w(
                    TAG,
                    "No se encontró el chat del contacto de la llamada perdida " +
                        "callId=${signal.callId}."
                )
                return@launch
            }
            store.saveMissedCall(
                callId = signal.callId,
                conversationId = conversation.id,
                peerIdentityId = signal.senderIdentityId,
                createdAt = signal.createdAt,
                diagnostic = diagnostic
            )
            if (activeAccountId == accountId) {
                if (activeConversationId == conversation.id) {
                    _callLogs.value = store.callLogs(conversation.id, accountId)
                }
                _conversations.value = visibleConversations(store, accountId)
            }
        }
    }

    fun updateConversationSettings(
        context: Context,
        serverOrigin: String,
        conversationId: String,
        settings: ConversationSettings
    ) {
        val accountId = activeAccountId ?: return
        viewModelScope.launch(Dispatchers.IO) {
            _conversationSettingsError.value = null
            try {
                val store = requireNotNull(chatStore)
                store.updateConversationSettings(conversationId, settings)
                ChatNotificationPublisher.refreshConversation(
                    context.applicationContext,
                    store,
                    serverOrigin,
                    accountId,
                    conversationId
                )
                val conversations = visibleConversations(store, accountId)
                if (activeAccountId == accountId) _conversations.value = conversations
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                _conversationSettingsError.value =
                    exception.message ?: "No se pudieron guardar los ajustes del chat."
            }
        }
    }

    fun sendMessage(conversationId: String, plaintext: String): Job? {
        val text = plaintext.trim()
        if (text.isEmpty()) return null
        return sendPayload(conversationId, text, text.toByteArray(Charsets.UTF_8))
    }

    fun sendImage(conversationId: String, jpeg: ByteArray): Job? {
        val payload = try {
            ChatMessagePayload.encodeImage(jpeg)
        } catch (exception: IllegalArgumentException) {
            _messageSendError.value = exception.message ?: "No se pudo preparar la imagen."
            return null
        }
        return sendPayload(conversationId, ChatMessagePayload.IMAGE_PLACEHOLDER, payload)
    }

    suspend fun loadImageAttachment(messageId: String): ByteArray? =
        withContext(Dispatchers.IO) {
            chatStore?.imageAttachment(messageId)
        }

    fun loadFileTransfers(conversationId: String) {
        val accountId = activeAccountId ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val store = requireNotNull(chatStore)
                val server = store.conversationServerOrigin(conversationId, accountId)
                val all = store.fileTransfers(server, accountId)
                val now = System.currentTimeMillis()
                val cutoff = now - FILE_TRANSFER_RETENTION_MILLIS
                val idleCutoff = now - FILE_TRANSFER_IDLE_TIMEOUT_MILLIS
                all.filter {
                    it.state in setOf("CANCELLED", "ERROR", "EXPIRED") && it.updatedAt < cutoff
                }.forEach { expired ->
                    runCatching { fileTransferFiles?.delete(expired) }
                    store.deleteFileTransfer(expired)
                }
                all.filter {
                    it.state !in setOf("COMPLETE", "CANCELLED", "ERROR", "EXPIRED") &&
                        it.updatedAt < idleCutoff
                }.forEach { stale ->
                    fileTransferFiles?.cleanupExpiredTransfer(stale)
                    store.clearFileTransferChunks(stale.transferId)
                    store.saveFileTransfer(stale.copy(state = "EXPIRED", updatedAt = now))
                }
                val scopedTransfers = store.fileTransfers(server, accountId)
                fileTransferFiles?.cleanupOrphans(
                    server,
                    accountId,
                    scopedTransfers.map { it.privatePath }.toSet(),
                    cutoff
                )
                scopedTransfers.groupBy { it.conversationId }.forEach { (scope, scoped) ->
                    fileTransferFiles?.cleanupOrphans(
                        server,
                        accountId,
                        scoped.flatMap { listOfNotNull(it.privatePath, it.audioFilePath) }.toSet(),
                        cutoff,
                        scope
                    )
                }
                val transfers = store.fileTransfers(server, accountId, conversationId)
                if (activeAccountId == accountId) {
                    _fileTransfers.value = transfers
                    _fileTransferProgress.value = transfers.associate {
                        it.transferId to store.fileTransferChunkCount(it.transferId)
                    }
                }
            }.onFailure { Log.w(TAG, "No se pudieron cargar las transferencias.", it) }
        }
    }

    fun sendFileTransfer(
        context: Context,
        conversationId: String,
        uri: Uri,
        compressVideo: Boolean = false,
        zipAudio: Boolean = false,
        expectMp3: Boolean = false
    ): Job? {
        val accountId = activeAccountId ?: return null
        return viewModelScope.launch(Dispatchers.IO) {
            _messageSendError.value = null
            val transferId = UUID.randomUUID().toString()
            var diagnosticFileName = uri.lastPathSegment
                ?.substringAfterLast('/')
                ?.takeIf(String::isNotBlank)
                ?: "archivo"
            var diagnosticMimeType: String? = null
            var diagnosticFileSize: Long? = null
            var diagnosticStage = "LOAD_CONVERSATION"
            var copiedPath: String? = null
            var copiedAudioPath: String? = null
            var copiedServer: String? = null
            var transferFiles: FileTransferFiles? = null
            var diagnosticTransfer: LocalFileTransfer? = null
            recordFileTransferDiagnostic(
                transferId = transferId,
                stage = "START",
                detail = "Comenzó la preparación del archivo seleccionado.",
                fileName = diagnosticFileName,
                state = "PREPARING",
                conversationId = conversationId
            )
            try {
                val store = requireNotNull(chatStore)
                val conversation = store.conversations(accountId)
                    .firstOrNull { it.id == conversationId }
                    ?: error("No se encontró la conversación.")
                val recipientIdentity = requireNotNull(conversation.peerIdentityId) {
                    "Solo se admiten transferencias a chats directos configurados."
                }
                val recipientDevice = requireNotNull(conversation.peerDeviceId) {
                    "No se encontró el dispositivo del destinatario."
                }
                val server = store.conversationServerOrigin(conversationId, accountId)
                val files = requireNotNull(fileTransferFiles)
                transferFiles = files
                val displayName = files.displayName(context.contentResolver, uri)
                diagnosticFileName = displayName
                diagnosticMimeType = context.contentResolver.getType(uri)
                diagnosticStage = if (expectMp3) "VALIDATE_MP3" else "PREPARE_FILE"
                recordFileTransferDiagnostic(
                    transferId = transferId,
                    stage = diagnosticStage,
                    detail = "Validando formato y metadatos del archivo de origen.",
                    fileName = displayName,
                    mimeType = diagnosticMimeType,
                    state = "PREPARING",
                    conversationId = conversationId,
                    remoteIdentityId = recipientIdentity,
                    remoteDeviceId = recipientDevice
                )
                val detectedAudio = if (expectMp3) {
                    requireNotNull(
                        Mp3TransferProcessor.inspect(
                            context,
                            uri,
                            displayName,
                            context.contentResolver.getType(uri)
                        )
                    ) { "El archivo seleccionado no contiene audio MP3 válido." }
                } else null
                require(!zipAudio || detectedAudio != null)
                val shouldCompress = compressVideo ||
                    conversation.videoCompressionMode == VideoCompressionMode.COMPRESS
                val originalName = displayName
                var originalAudio: FileTransferFiles.PreparedFile? = null
                var copiedAudioMetadata: Mp3AudioMetadata? = null
                val prepared = when {
                    detectedAudio != null -> {
                        diagnosticStage = "COPY_MP3_PRIVATE"
                        val raw = files.prepareOutgoing(
                            context.contentResolver,
                            uri,
                            server,
                            accountId,
                            transferId,
                            displayNameOverride = displayName,
                            mimeTypeOverride = "audio/mpeg",
                            conversationId = conversationId,
                            pathSuffix = if (zipAudio) "audio" else "source"
                        )
                        copiedAudioPath = raw.path
                        originalAudio = raw
                        copiedAudioMetadata = Mp3TransferProcessor.inspect(
                            files.fileForPath(server, accountId, raw.path, conversationId)
                        ).copy(fileSize = raw.size, sha256 = raw.sha256)
                        copiedServer = server
                        if (zipAudio) {
                            diagnosticStage = "ARCHIVE_MP3_ZIP"
                            val output = files.createCompressionOutput(
                                server,
                                accountId,
                                transferId,
                                conversationId
                            )
                            try {
                                val archive = Mp3TransferProcessor.zipMp3(
                                    files.fileForPath(server, accountId, raw.path, conversationId),
                                    output,
                                    raw.name
                                )
                                files.prepareOutgoingFile(
                                    archive,
                                    server,
                                    accountId,
                                    transferId,
                                    raw.name.substringBeforeLast('.', raw.name)
                                        .take(232) + ".mp3.zip",
                                    "application/zip",
                                    conversationId = conversationId
                                )
                            } finally {
                                files.deleteCompressionOutput(
                                    server,
                                    accountId,
                                    transferId,
                                    conversationId
                                )
                            }
                        } else {
                            raw
                        }
                    }
                    shouldCompress && FileTransferFiles.isVideo(context.contentResolver, uri) -> {
                        diagnosticStage = "COMPRESS_VIDEO"
                        val originalSize = requireNotNull(
                            files.sourceSize(context.contentResolver, uri)
                        ) { "No se pudo determinar el tamaño del video seleccionado." }
                        require(originalSize in 1..FileTransferFiles.MAX_FILE_SIZE) {
                            "El video supera el límite de 3 GiB o está vacío."
                        }
                        diagnosticFileSize = originalSize
                        val output = files.createCompressionOutput(
                            server,
                            accountId,
                            transferId,
                            conversationId
                        )
                        val compressed = VideoCompressionProcessor.compress(
                            context.applicationContext,
                            uri,
                            output
                        )
                        try {
                            require(compressed.length() < originalSize) {
                                "El video comprimido no quedó más pequeño que el original."
                            }
                            val mp4Name = originalName.substringBeforeLast('.', originalName) + ".mp4"
                            files.prepareOutgoingFile(
                                compressed,
                                server,
                                accountId,
                                transferId,
                                mp4Name,
                                "video/mp4",
                                conversationId = conversationId
                            )
                        } finally {
                            files.deleteCompressionOutput(
                                server,
                                accountId,
                                transferId,
                                conversationId
                            )
                        }
                    }
                    else -> {
                        diagnosticStage = "COPY_FILE_PRIVATE"
                        files.prepareOutgoing(
                            context.contentResolver,
                            uri,
                            server,
                            accountId,
                            transferId,
                            conversationId = conversationId
                        )
                    }
                }
                diagnosticStage = "REGISTER_TRANSFER"
                copiedPath = prepared.path
                copiedAudioPath = originalAudio?.path?.takeIf { it != prepared.path }
                copiedServer = server
                diagnosticMimeType = prepared.mimeType
                diagnosticFileSize = prepared.size
                val chunks = ((prepared.size + FileTransferFiles.CHUNK_SIZE - 1) /
                    FileTransferFiles.CHUNK_SIZE).toInt()
                val now = System.currentTimeMillis()
                val transfer = LocalFileTransfer(
                    transferId = transferId,
                    serverOrigin = server,
                    localAccountId = accountId,
                    conversationId = conversationId,
                    remoteIdentityId = recipientIdentity,
                    remoteDeviceId = recipientDevice,
                    fileName = prepared.name,
                    mimeType = prepared.mimeType,
                    fileSize = prepared.size,
                    totalChunks = chunks,
                    chunkSize = FileTransferFiles.CHUNK_SIZE,
                    fileSha256 = prepared.sha256,
                    direction = "SEND",
                    state = "PENDING",
                    privatePath = prepared.path,
                    createdAt = now,
                    updatedAt = now,
                    audioFilePath = originalAudio?.path,
                    audioFileSize = originalAudio?.size,
                    audioDurationMs = copiedAudioMetadata?.durationMs,
                    audioBitrate = copiedAudioMetadata?.bitrate,
                    audioSampleRate = copiedAudioMetadata?.sampleRate,
                    audioChannelCount = copiedAudioMetadata?.channelCount,
                    audioFileSha256 = originalAudio?.sha256,
                    audioIsZip = detectedAudio != null && zipAudio
                )
                diagnosticTransfer = transfer
                recordFileTransferDiagnostic(
                    transfer = transfer,
                    stage = "PREPARED",
                    detail = "Archivo preparado en almacenamiento privado; " +
                        "chunks=${transfer.totalChunks}, chunk_size=${transfer.chunkSize}, " +
                        "zip_audio=${transfer.audioIsZip}, video_compression=$shouldCompress.",
                    state = "PENDING",
                    totalChunks = chunks
                )
                diagnosticStage = "SAVE_TRANSFER"
                store.saveFileTransfer(transfer)
                copiedPath = null
                copiedAudioPath = null
                refreshFileTransfers(conversationId, server, accountId, store)
                sendFileTransferStart(transfer, resume = false)
            } catch (cancelled: CancellationException) {
                recordFileTransferDiagnostic(
                    transfer = diagnosticTransfer,
                    transferId = transferId,
                    stage = "CANCELLED",
                    detail = "La preparación fue cancelada.",
                    fileName = diagnosticFileName,
                    mimeType = diagnosticMimeType,
                    sizeBytes = diagnosticFileSize,
                    state = "CANCELLED",
                    conversationId = conversationId,
                    exception = cancelled
                )
                val path = copiedPath
                val origin = copiedServer
                if (path != null && origin != null) {
                    runCatching { transferFiles?.deleteSource(origin, accountId, path, conversationId) }
                }
                val audioPath = copiedAudioPath
                if (audioPath != null && origin != null) {
                    runCatching {
                        transferFiles?.deleteSource(origin, accountId, audioPath, conversationId)
                    }
                }
                throw cancelled
            } catch (exception: Exception) {
                recordFileTransferDiagnostic(
                    transfer = diagnosticTransfer,
                    transferId = transferId,
                    stage = diagnosticStage,
                    detail = "Falló la preparación o el inicio de la transferencia.",
                    fileName = diagnosticFileName,
                    mimeType = diagnosticMimeType,
                    sizeBytes = diagnosticFileSize,
                    state = "ERROR",
                    conversationId = conversationId,
                    exception = exception
                )
                val path = copiedPath
                val origin = copiedServer
                if (path != null && origin != null) {
                    runCatching { transferFiles?.deleteSource(origin, accountId, path, conversationId) }
                }
                val audioPath = copiedAudioPath
                if (audioPath != null && origin != null) {
                    runCatching {
                        transferFiles?.deleteSource(origin, accountId, audioPath, conversationId)
                    }
                }
                _messageSendError.value = exception.message ?: "No se pudo preparar el archivo."
                Log.w(TAG, "No se pudo iniciar la transferencia.", exception)
            }
        }
    }

    fun inspectMp3(context: Context, uri: Uri): Mp3AudioMetadata? {
        val files = requireNotNull(fileTransferFiles)
        val name = files.displayName(context.contentResolver, uri)
        return Mp3TransferProcessor.inspect(
            context,
            uri,
            name,
            context.contentResolver.getType(uri)
        )
    }

    fun sendMp3Transfer(
        context: Context,
        conversationId: String,
        uri: Uri,
        zipAudio: Boolean
    ): Job? = sendFileTransfer(
        context = context,
        conversationId = conversationId,
        uri = uri,
        zipAudio = zipAudio,
        expectMp3 = true
    )

    fun reportFileSendError(
        message: String,
        conversationId: String,
        uri: Uri,
        exception: Throwable
    ) {
        _messageSendError.value = message
        recordFileTransferDiagnostic(
            transferId = UUID.randomUUID().toString(),
            stage = "DOCUMENT_SELECTION",
            detail = "No se pudo validar el archivo seleccionado.",
            fileName = uri.lastPathSegment?.substringAfterLast('/')?.takeIf(String::isNotBlank),
            state = "ERROR",
            conversationId = conversationId,
            exception = exception
        )
    }

    fun cancelFileTransfer(transfer: LocalFileTransfer) {
        val event = JSONObject().put("type", "file_transfer_cancel")
            .put("transfer_id", transfer.transferId)
        realtimeClient?.sendFileTransferControl(event)
        updateFileTransfer(transfer.copy(audioFilePath = null), "CANCELLED")
        viewModelScope.launch(Dispatchers.IO) {
            fileTransferSendMutex.withLock {
                try {
                    requireNotNull(fileTransferFiles).delete(transfer)
                    requireNotNull(chatStore).clearFileTransferChunks(transfer.transferId)
                    _fileTransferProgress.update { it - transfer.transferId }
                } catch (exception: Exception) {
                    _messageSendError.value =
                        exception.message ?: "No se pudo limpiar la transferencia cancelada."
                    Log.w(TAG, "No se pudo limpiar la transferencia cancelada.", exception)
                }
            }
        }
    }

    fun resumeFileTransfer(transfer: LocalFileTransfer) {
        sendFileTransferStart(transfer, resume = transfer.state != "PENDING")
    }

    fun openReceivedFile(context: Context, transfer: LocalFileTransfer) {
        try {
            require(transfer.direction == "RECEIVE" && transfer.state == "COMPLETE")
            val file = requireNotNull(fileTransferFiles).fileFor(transfer)
            require(file.isFile) { "El archivo recibido ya no está disponible." }
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file
            )
            val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, transfer.mimeType)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            context.startActivity(Intent.createChooser(intent, transfer.fileName))
        } catch (exception: Exception) {
            _messageSendError.value = exception.message ?: "No se pudo abrir el archivo."
        }
    }

    fun videoFileFor(transfer: LocalFileTransfer): java.io.File? = try {
        require(transfer.mimeType.startsWith("video/") && transfer.state == "COMPLETE")
        requireNotNull(fileTransferFiles).fileFor(transfer).takeIf { it.isFile }
    } catch (exception: Exception) {
        Log.w(TAG, "No se pudo localizar el video local.", exception)
        null
    }

    fun audioFileFor(transfer: LocalFileTransfer): java.io.File? = try {
        requireNotNull(fileTransferFiles).audioFileFor(transfer)?.takeIf { it.isFile }
    } catch (exception: Exception) {
        Log.w(TAG, "No se pudo localizar el MP3 local.", exception)
        null
    }

    fun audioTransferDiskBytes(transfer: LocalFileTransfer): Long {
        return try {
            val transferFile = requireNotNull(fileTransferFiles).fileFor(transfer)
                .takeIf { it.isFile }
            val audioFile = fileTransferFiles?.audioFileFor(transfer)?.takeIf { it.isFile }
            when {
                transferFile == null && audioFile == null -> 0L
                transferFile == null -> audioFile!!.length()
                audioFile == null || transferFile.canonicalFile == audioFile.canonicalFile ->
                    transferFile.length()
                else -> transferFile.length() + audioFile.length()
            }
        } catch (exception: Exception) {
            Log.w(TAG, "No se pudo calcular el almacenamiento local del MP3.", exception)
            0L
        }
    }

    fun exportAudio(context: Context, transfer: LocalFileTransfer, destination: Uri): Job =
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val source = requireNotNull(audioFileFor(transfer)) {
                    "El MP3 local ya no está disponible."
                }
                val output = requireNotNull(context.contentResolver.openOutputStream(destination, "w")) {
                    "No se pudo abrir el destino para guardar el audio."
                }
                source.inputStream().use { input ->
                    output.use { input.copyTo(it, FileTransferFiles.BUFFER_SIZE) }
                }
            } catch (exception: Exception) {
                _messageSendError.value = exception.message ?: "No se pudo guardar el audio."
                Log.w(TAG, "No se pudo exportar el MP3.", exception)
            }
        }

    fun deleteLocalFileTransfer(context: Context, transfer: LocalFileTransfer): Job =
        viewModelScope.launch(Dispatchers.IO) {
            try {
                require(transfer.state in setOf("COMPLETE", "CANCELLED", "ERROR", "EXPIRED")) {
                    "No se puede eliminar una transferencia activa."
                }
                (context.applicationContext as? com.example.jchat.JChatApplication)?.audioPlaybackManager
                    ?.stopIfCurrent(transfer.transferId)
                requireNotNull(fileTransferFiles).delete(transfer)
                val store = requireNotNull(chatStore)
                store.deleteFileTransfer(transfer)
                _fileTransfers.update { current ->
                    current.filterNot { it.transferId == transfer.transferId }
                }
                _fileTransferProgress.update { it - transfer.transferId }
            } catch (exception: Exception) {
                _messageSendError.value =
                    exception.message ?: "No se pudo eliminar la copia local del archivo."
                Log.w(TAG, "No se pudo eliminar la copia local de la transferencia.", exception)
            }
        }

    suspend fun loadFileTransferThumbnail(transfer: LocalFileTransfer): Bitmap? =
        withContext(Dispatchers.IO) {
            if (!transfer.mimeType.startsWith("video/") ||
                (transfer.direction == "RECEIVE" && transfer.state != "COMPLETE")
            ) {
                return@withContext null
            }
            val file = try {
                requireNotNull(fileTransferFiles).fileFor(transfer)
            } catch (exception: Exception) {
                Log.w(TAG, "No se pudo localizar el video para su vista previa.", exception)
                return@withContext null
            }
            if (!file.isFile) return@withContext null

            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(file.absolutePath)
                retriever.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            } catch (exception: RuntimeException) {
                Log.w(TAG, "No se pudo generar la vista previa del video.", exception)
                null
            } finally {
                try {
                    retriever.release()
                } catch (exception: RuntimeException) {
                    Log.w(TAG, "No se pudo liberar el lector de vista previa del video.", exception)
                }
            }
        }

    private fun sendFileTransferStart(transfer: LocalFileTransfer, resume: Boolean) {
        val sent = realtimeClient?.sendFileTransferControl(
            JSONObject()
                .put("type", if (resume) "file_transfer_resume" else "file_transfer_start")
                .put("transfer_id", transfer.transferId)
                .put("conversation_id", transfer.conversationId)
                .put("recipient_identity_id", transfer.remoteIdentityId)
                .put("recipient_device_id", transfer.remoteDeviceId)
                .put("file_name", transfer.fileName)
                .put("mime_type", transfer.mimeType)
                .put("file_size", transfer.fileSize)
                .put("total_chunks", transfer.totalChunks)
                .put("chunk_size", transfer.chunkSize)
                .put("file_sha256", transfer.fileSha256)
                .put("client_created_at", transfer.createdAt)
        ) ?: false
        if (sent) {
            updateFileTransfer(
                transfer,
                "OFFERED",
                if (resume) {
                    "Realtime aceptó poner la oferta de reanudación en cola."
                } else {
                    "Realtime aceptó poner la oferta inicial en cola."
                }
            )
        } else {
            recordFileTransferDiagnostic(
                transfer = transfer,
                stage = "SEND_OFFER_FAILED",
                detail = if (realtimeClient == null) {
                    "No hay cliente Realtime asociado."
                } else {
                    "Realtime no pudo encolar el evento de inicio/reanudación."
                }
            )
        }
    }

    private fun updateFileTransfer(
        transfer: LocalFileTransfer,
        state: String,
        diagnosticDetail: String? = null
    ) {
        val updated = transfer.copy(state = state, updatedAt = System.currentTimeMillis())
        requireNotNull(chatStore).saveFileTransfer(updated)
        _fileTransfers.update { current ->
            current.map { if (it.transferId == transfer.transferId) updated else it }
        }
        recordFileTransferDiagnostic(
            transfer = updated,
            stage = "STATE_UPDATE",
            detail = diagnosticDetail ?: "El estado local cambió a $state.",
            acknowledgedChunks = _fileTransferProgress.value[transfer.transferId]
        )
        if (state in setOf("COMPLETE", "CANCELLED", "ERROR", "EXPIRED")) {
            inFlightFileChunks.remove(transfer.transferId)
            acknowledgedFileChunks.remove(transfer.transferId)
            nextFileChunkIndex.remove(transfer.transferId)
        }
    }

    private fun recordFileTransferDiagnostic(
        transferId: String? = null,
        stage: String,
        detail: String,
        transfer: LocalFileTransfer? = null,
        fileName: String? = null,
        mimeType: String? = null,
        sizeBytes: Long? = null,
        audioSizeBytes: Long? = null,
        direction: String? = null,
        state: String? = null,
        conversationId: String? = null,
        remoteIdentityId: String? = null,
        remoteDeviceId: String? = null,
        acknowledgedChunks: Int? = null,
        totalChunks: Int? = null,
        chunkSize: Int? = null,
        exception: Throwable? = null
    ) {
        val diagnosticTransferId = transferId ?: requireNotNull(transfer).transferId
        val now = System.currentTimeMillis()
        val exceptionDetail = exception?.let {
            "\n${it.javaClass.name}: ${it.message ?: "sin mensaje"}\n" +
                Log.getStackTraceString(it).take(MAX_FILE_TRANSFER_STACK_TRACE_LENGTH)
        }.orEmpty()
        val latestDetail = (detail + exceptionDetail).take(MAX_FILE_TRANSFER_DETAIL_LENGTH)
        val eventLine = buildString {
            append(Instant.ofEpochMilli(now))
            append(" stage=")
            append(stage)
            append(" state=")
            append(state ?: transfer?.state ?: "UNKNOWN")
            append(" detail=")
            append(latestDetail.replace('\n', ' ').take(MAX_FILE_TRANSFER_EVENT_LENGTH))
        }
        val realtime = realtimeClient?.status?.value
        _fileTransferDiagnostics.update { current ->
            val previous = current.firstOrNull { it.transferId == diagnosticTransferId }
            val diagnostic = FileTransferDiagnostic(
                transferId = diagnosticTransferId,
                conversationId = conversationId ?: transfer?.conversationId
                    ?: previous?.conversationId,
                fileName = fileName ?: transfer?.fileName ?: previous?.fileName ?: "archivo",
                mimeType = mimeType ?: transfer?.mimeType ?: previous?.mimeType,
                sizeBytes = sizeBytes ?: transfer?.fileSize ?: previous?.sizeBytes,
                audioSizeBytes = audioSizeBytes ?: transfer?.audioFileSize
                    ?: previous?.audioSizeBytes,
                direction = direction ?: transfer?.direction ?: previous?.direction ?: "SEND",
                state = state ?: transfer?.state ?: previous?.state ?: "UNKNOWN",
                stage = stage,
                detail = latestDetail,
                updatedAt = now,
                remoteIdentityId = remoteIdentityId ?: transfer?.remoteIdentityId
                    ?: previous?.remoteIdentityId,
                remoteDeviceId = remoteDeviceId ?: transfer?.remoteDeviceId
                    ?: previous?.remoteDeviceId,
                acknowledgedChunks = acknowledgedChunks
                    ?: _fileTransferProgress.value[transferId]
                    ?: previous?.acknowledgedChunks,
                totalChunks = totalChunks ?: transfer?.totalChunks ?: previous?.totalChunks,
                chunkSize = chunkSize ?: transfer?.chunkSize ?: previous?.chunkSize,
                recentEvents = (previous?.recentEvents.orEmpty() + eventLine)
                    .takeLast(MAX_FILE_TRANSFER_RECENT_EVENTS),
                realtimeState = realtime?.state?.name,
                realtimeDiagnostic = realtime?.diagnostic
                    ?.take(MAX_FILE_TRANSFER_REALTIME_DIAGNOSTIC_LENGTH)
            )
            (listOf(diagnostic) + current.filterNot {
                it.transferId == diagnosticTransferId
            })
                .take(MAX_FILE_TRANSFER_DIAGNOSTICS)
        }
    }

    fun clearFileTransferDiagnostics() {
        _fileTransferDiagnostics.value = emptyList()
    }

    private fun refreshFileTransfers(
        conversationId: String,
        server: String,
        accountId: String,
        store: SqlCipherChatStore
    ) {
        val transfers = store.fileTransfers(server, accountId, conversationId)
        _fileTransfers.value = transfers
        _fileTransferProgress.value = transfers.associate {
            it.transferId to store.fileTransferChunkCount(it.transferId)
        }
    }

    private fun localFileTransfer(
        transferId: String,
        serverOrigin: String,
        accountId: String
    ): LocalFileTransfer? = chatStore?.fileTransfer(transferId, serverOrigin, accountId)

    private suspend fun handleCallSignal(
        store: SqlCipherChatStore,
        accountId: String,
        signal: CallSignal
    ) {
        if (activeAccountId != accountId) return
        if (signal.type == CallEventType.INVITE) {
            val rejectionReason = try {
                ensureLocalRealtimeIdentity()
                val serverOrigin = realtimeServerUrl
                    ?: return rejectCallInvite(signal, "realtime_server_missing")
                val ownerIdentityId = localIdentityId
                    ?: return rejectCallInvite(signal, "local_identity_missing")
                val ownerDeviceId = localDeviceId
                    ?: return rejectCallInvite(signal, "local_device_missing")
                when {
                    signal.recipientIdentityId != ownerIdentityId ->
                        "recipient_identity_mismatch"
                    signal.recipientDeviceId != null &&
                        signal.recipientDeviceId != ownerDeviceId ->
                        "recipient_device_mismatch"
                    signal.expiresAt <= System.currentTimeMillis() ->
                        "invitation_expired"
                    else -> {
                        val rule = store.callAccessRule(
                            serverOrigin,
                            accountId,
                            ownerIdentityId,
                            signal.senderIdentityId
                        )
                        when {
                            rule == null -> "call_permission_missing"
                            rule.blocked -> "call_peer_blocked"
                            !rule.allowed -> "call_permission_revoked"
                            else -> null
                        }
                    }
                }
            } catch (exception: Exception) {
                Log.w(
                    TAG,
                    "No se pudo verificar el permiso local de una llamada.",
                    exception
                )
                "call_permission_check_failed"
            }
            if (rejectionReason != null) {
                rejectCallInvite(signal, rejectionReason)
                return
            }
            if (_activeCallSignal.value?.callId?.let { it != signal.callId } == true) {
                if (realtimeClient?.sendCallResponse(
                        CallEventType.BUSY,
                        signal,
                        JSONObject().put("reason", "busy")
                    ) != true
                ) {
                    Log.w(TAG, "No se pudo responder ocupado a una segunda llamada.")
                }
                appContext?.let { CallNotificationPublisher.cancel(it, signal.callId) }
                return
            }
            if (realtimeClient?.sendCallResponse(CallEventType.RINGING, signal) != true) {
                Log.w(TAG, "No se pudo confirmar la invitación autorizada.")
                appContext?.let { CallNotificationPublisher.cancel(it, signal.callId) }
                return
            }
            publishIncomingCallNotification(signal)
            _activeCallSignal.value = signal
            _callSignals.tryEmit(signal)
            return
        }

        ensureLocalRealtimeIdentity()
        if (signal.recipientIdentityId != localIdentityId ||
            (signal.recipientDeviceId != null && signal.recipientDeviceId != localDeviceId)
        ) {
            return
        }
        val activeCall = _activeCallSignal.value ?: return
        if (activeCall.callId != signal.callId) return

        if (
            signal.type in setOf(
                CallEventType.ACCEPT,
                CallEventType.REJECT,
                CallEventType.BUSY,
                CallEventType.END,
                CallEventType.CANCEL,
                CallEventType.TERMINATION_ACK,
                CallEventType.TIMEOUT,
                CallEventType.INVITATION_CANCELLED
            )
        ) {
            appContext?.let { CallNotificationPublisher.cancel(it, signal.callId) }
        }
        _callSignals.tryEmit(signal)
        _activeCallSignal.value = if (
            signal.type in setOf(
                CallEventType.REJECT,
                CallEventType.BUSY,
                CallEventType.END,
                CallEventType.CANCEL,
                CallEventType.TERMINATION_ACK,
                CallEventType.TIMEOUT,
                CallEventType.INVITATION_CANCELLED
            )
        ) {
            null
        } else {
            signal
        }
    }

    private fun rejectCallInvite(signal: CallSignal, reason: String = "unavailable") {
        appContext?.let { CallNotificationPublisher.cancel(it, signal.callId) }
        val unavailable = JSONObject().put("reason", reason)
        if (realtimeClient?.sendCallResponse(
                CallEventType.REJECT,
                signal,
                unavailable
            ) != true
        ) {
            Log.w(TAG, "No se pudo enviar el rechazo automático de llamada.")
        }
    }

    private fun publishIncomingCallNotification(signal: CallSignal) {
        val context = appContext ?: return
        val application = context.applicationContext as? JChatApplication ?: return
        if (application.isForeground) return
        try {
            CallNotificationPublisher.showIncoming(
                context,
                IncomingCallPush(
                    callId = signal.callId,
                    senderIdentityId = signal.senderIdentityId,
                    recipientIdentityId = signal.recipientIdentityId,
                    recipientDeviceId = signal.recipientDeviceId,
                    callType = signal.kind.wireValue,
                    expiresAt = signal.expiresAt
                )
            )
            NotificationDiagnosticStore.record(
                context,
                "CALL_NOTIFICATION",
                "PUBLISHED",
                "Se publicó una llamada entrante autorizada."
            )
        } catch (exception: Exception) {
            NotificationDiagnosticStore.record(
                context,
                "CALL_NOTIFICATION",
                "ERROR",
                "Falló la notificación de llamada: ${exception.javaClass.simpleName}."
            )
            Log.e(TAG, "No se pudo notificar una llamada entrante.", exception)
        }
    }

    private suspend fun handleFileTransferEvent(
        store: SqlCipherChatStore,
        accountId: String,
        event: RealtimeInboundEvent
    ) {
        when (event) {
            is RealtimeInboundEvent.RecipientOnline -> {
                onlineRecipients += "${event.recipientIdentityId}:${event.recipientDeviceId}"
                val transfers = store.fileTransfers(
                    realtimeServerUrl ?: return,
                    accountId
                ).filter {
                    it.direction == "SEND" &&
                        it.remoteIdentityId == event.recipientIdentityId &&
                        it.remoteDeviceId == event.recipientDeviceId &&
                        it.state in setOf("PENDING", "OFFERED", "SENDING", "WAITING_COMPLETION")
                }
                transfers.forEach { transfer ->
                    sendFileTransferStart(transfer, resume = transfer.state != "PENDING")
                }
            }
            is RealtimeInboundEvent.FileTransferOffer -> try {
                receiveFileOffer(store, accountId, event)
            } catch (exception: Exception) {
                recordFileTransferDiagnostic(
                    transferId = event.transferId,
                    stage = "REJECT_OFFER",
                    detail = "No se pudo aceptar la oferta recibida.",
                    fileName = event.fileName,
                    mimeType = event.mimeType,
                    sizeBytes = event.fileSize,
                    direction = "RECEIVE",
                    state = "ERROR",
                    conversationId = event.conversationId,
                    remoteIdentityId = event.senderIdentityId,
                    remoteDeviceId = event.senderDeviceId,
                    totalChunks = event.totalChunks,
                    chunkSize = event.chunkSize,
                    exception = exception
                )
                _messageSendError.value =
                    exception.message ?: "No se pudo recibir la oferta del archivo."
                Log.w(TAG, "No se pudo aceptar la oferta de transferencia.", exception)
                sendFileTransferError(
                    event.transferId,
                    "invalid_offer",
                    exception.message ?: "La oferta de transferencia no es válida."
                )
            }
            is RealtimeInboundEvent.FileTransferAccept -> {
                val transfer = findCurrentTransfer(store, accountId, event.transferId) ?: return
                if (transfer.direction != "SEND") return
                if (transfer.remoteIdentityId != event.recipientIdentityId ||
                    transfer.remoteDeviceId != event.recipientDeviceId
                ) {
                    recordFileTransferDiagnostic(
                        transfer = transfer,
                        stage = "ACCEPT_IDENTITY_MISMATCH",
                        detail = "La aceptación no coincide con el destinatario configurado: " +
                            "identity=${event.recipientIdentityId}, device=${event.recipientDeviceId}."
                    )
                    return
                }
                if (!isAcceptableFileTransferAcceptState(transfer.state)) {
                    recordFileTransferDiagnostic(
                        transfer = transfer,
                        stage = "ACCEPT_IGNORED",
                        detail = "Se ignoró aceptación porque el estado local era ${transfer.state}."
                    )
                    return
                }
                val durable = event.receivedChunks.distinct()
                require(durable.all { it in 0 until transfer.totalChunks })
                store.replaceFileTransferChunks(transfer.transferId, durable)
                acknowledgedFileChunks[transfer.transferId] =
                    ConcurrentHashMap.newKeySet<Int>().also { it.addAll(durable) }
                nextFileChunkIndex[transfer.transferId] = 0
                inFlightFileChunks[transfer.transferId] = ConcurrentHashMap.newKeySet()
                updateFileTransfer(
                    transfer,
                    "SENDING",
                    "El destinatario aceptó la transferencia; " +
                        "${durable.size}/${transfer.totalChunks} fragmentos ya estaban confirmados."
                )
                sendMoreFileChunks(store, transfer)
            }
            is RealtimeInboundEvent.FileChunkAck -> {
                val transfer = findCurrentTransfer(store, accountId, event.transferId) ?: return
                if (transfer.direction != "SEND") return
                if (event.recipientIdentityId != transfer.remoteIdentityId ||
                    event.recipientDeviceId != transfer.remoteDeviceId
                ) {
                    recordFileTransferDiagnostic(
                        transfer = transfer,
                        stage = "ACK_IDENTITY_MISMATCH",
                        detail = "ACK de identidad no esperada: " +
                            "identity=${event.recipientIdentityId}, device=${event.recipientDeviceId}."
                    )
                    return
                }
                if (event.chunkIndex !in 0 until transfer.totalChunks) {
                    recordFileTransferDiagnostic(
                        transfer = transfer,
                        stage = "ACK_INDEX_INVALID",
                        detail = "Índice de ACK fuera de rango: ${event.chunkIndex}."
                    )
                    return
                }
                val chunk = requireNotNull(fileTransferFiles).readChunk(transfer, event.chunkIndex)
                val hash = chunk.sha256Hex()
                if (hash != event.chunkSha256) {
                    recordFileTransferDiagnostic(
                        transfer = transfer,
                        stage = "ACK_HASH_MISMATCH",
                        detail = "El SHA-256 del ACK no coincide para el fragmento ${event.chunkIndex}."
                    )
                    sendFileTransferError(transfer.transferId, "chunk_hash_mismatch", "El hash ACK no coincide.")
                    return
                }
                store.saveFileTransferChunk(transfer.transferId, event.chunkIndex, hash)
                val acknowledged = acknowledgedFileChunks.getOrPut(transfer.transferId) {
                    ConcurrentHashMap.newKeySet()
                }
                val isNewAcknowledgment = acknowledged.add(event.chunkIndex)
                inFlightFileChunks[transfer.transferId]?.remove(event.chunkIndex)
                _fileTransferProgress.update { it + (transfer.transferId to acknowledged.size) }
                val diagnosticInterval = maxOf(1, transfer.totalChunks / 10)
                if (
                    isNewAcknowledgment &&
                    (acknowledged.size % diagnosticInterval == 0 ||
                        acknowledged.size == transfer.totalChunks)
                ) {
                    recordFileTransferDiagnostic(
                        transfer = transfer,
                        stage = "CHUNK_ACK",
                        detail = "El destinatario confirmó ${acknowledged.size} de " +
                            "${transfer.totalChunks} fragmentos.",
                        state = "SENDING",
                        acknowledgedChunks = acknowledged.size
                    )
                }
                sendMoreFileChunks(store, transfer)
            }
            is RealtimeInboundEvent.FileTransferComplete -> {
                val transfer = findCurrentTransfer(store, accountId, event.transferId) ?: return
                val identitiesMatch = if (transfer.direction == "SEND") {
                    event.recipientIdentityId == transfer.remoteIdentityId &&
                        event.recipientDeviceId == transfer.remoteDeviceId
                } else {
                    event.recipientIdentityId == localIdentityId &&
                        event.recipientDeviceId == localDeviceId
                }
                if (!identitiesMatch) {
                    recordFileTransferDiagnostic(
                        transfer = transfer,
                        stage = "COMPLETE_IDENTITY_MISMATCH",
                        detail = "La confirmación final no coincide con la ruta esperada: " +
                            "identity=${event.recipientIdentityId}, device=${event.recipientDeviceId}."
                    )
                    return
                }
                if (event.fileSha256 != transfer.fileSha256) {
                    sendFileTransferError(transfer.transferId, "file_hash_mismatch", "El hash del archivo no coincide.")
                    updateFileTransfer(
                        transfer,
                        "ERROR",
                        "El SHA-256 informado por el peer no coincide con los metadatos locales."
                    )
                } else if (transfer.direction == "RECEIVE") {
                    if (
                        store.fileTransferChunkCount(transfer.transferId) != transfer.totalChunks ||
                        fileTransferFiles?.verify(transfer) != true
                    ) {
                        sendFileTransferError(
                            transfer.transferId,
                            "file_hash_mismatch",
                            "El archivo recibido no pasó la verificación SHA-256."
                        )
                        updateFileTransfer(
                            transfer,
                            "ERROR",
                            "Falló la verificación SHA-256 o faltan ACKs de fragmentos."
                        )
                        return
                    }
                    if (!completeIncomingTransfer(store, transfer)) return
                } else {
                    updateFileTransfer(transfer, "COMPLETE")
                }
                refreshFileTransfers(transfer.conversationId, transfer.serverOrigin, accountId, store)
            }
            is RealtimeInboundEvent.FileTransferStatus -> {
                findCurrentTransfer(store, accountId, event.transferId)?.let { transfer ->
                    if (
                        event.status == "offered" &&
                        transfer.state in setOf("SENDING", "WAITING_COMPLETION", "COMPLETE")
                    ) {
                        return@let
                    }
                    if (event.status == "recipient_offline") {
                        inFlightFileChunks.remove(transfer.transferId)
                        nextFileChunkIndex.remove(transfer.transferId)
                    }
                    updateFileTransfer(
                        transfer,
                        when (event.status) {
                            "recipient_offline" -> "PENDING"
                            "expired" -> "EXPIRED"
                            else -> if (event.status.startsWith("rejected_")) {
                                "ERROR"
                            } else {
                                event.status.uppercase()
                            }
                        },
                        "Realtime informó status=${event.status}."
                    )
                    if (event.status.startsWith("rejected_")) {
                        _messageSendError.value =
                            "Realtime rechazó la transferencia: ${event.status}."
                    }
                }
            }
            is RealtimeInboundEvent.FileTransferCancelled -> {
                findCurrentTransfer(store, accountId, event.transferId)?.let {
                    updateFileTransfer(
                        it.copy(audioFilePath = null),
                        "CANCELLED",
                        "El otro dispositivo canceló la transferencia."
                    )
                    cleanupCancelledTransfer(it)
                }
            }
            is RealtimeInboundEvent.FileTransferError -> {
                findCurrentTransfer(store, accountId, event.transferId)?.let {
                    updateFileTransfer(
                        it,
                        "ERROR",
                        "Realtime rechazó la transferencia: ${event.code}: ${event.message}"
                    )
                }
                _messageSendError.value = event.message
            }
            is RealtimeInboundEvent.BinaryFrame -> receiveFileChunk(store, accountId, event.bytes)
            else -> Unit
        }
    }

    private fun findCurrentTransfer(
        store: SqlCipherChatStore,
        accountId: String,
        transferId: String
    ): LocalFileTransfer? {
        val server = realtimeServerUrl ?: return null
        return store.fileTransfers(server, accountId).firstOrNull { it.transferId == transferId }
    }

    private fun receiveFileOffer(
        store: SqlCipherChatStore,
        accountId: String,
        event: RealtimeInboundEvent.FileTransferOffer
    ) {
        val server = realtimeServerUrl ?: return
        require(event.recipientIdentityId == localIdentityId)
        require(event.recipientDeviceId == localDeviceId)
        require(event.fileSize in 1..FileTransferFiles.MAX_FILE_SIZE)
        require(event.chunkSize in 1..FileTransferProtocol.MAX_CHUNK_SIZE)
        require(event.fileSha256.matches(Regex("[0-9a-f]{64}")))
        require(event.totalChunks.toLong() ==
            ((event.fileSize + event.chunkSize - 1) / event.chunkSize))
        val conversation = store.conversationForPeerIdentity(accountId, event.senderIdentityId)
            ?: error("No hay una conversación local con el emisor.")
        var transfer = store.fileTransfer(event.transferId, server, accountId)
        if (transfer == null) {
            val files = requireNotNull(fileTransferFiles)
            val path = files.createReceiverFile(
                server,
                accountId,
                event.transferId,
                event.fileSize,
                conversation.id
            )
            val now = System.currentTimeMillis()
            transfer = LocalFileTransfer(
                transferId = event.transferId,
                serverOrigin = server,
                localAccountId = accountId,
                conversationId = conversation.id,
                remoteIdentityId = event.senderIdentityId,
                remoteDeviceId = event.senderDeviceId,
                fileName = event.fileName.take(240),
                mimeType = event.mimeType.take(200),
                fileSize = event.fileSize,
                totalChunks = event.totalChunks,
                chunkSize = event.chunkSize,
                fileSha256 = event.fileSha256,
                direction = "RECEIVE",
                state = "RECEIVING",
                privatePath = path,
                createdAt = event.clientCreatedAt?.takeIf { it > 0L } ?: now,
                updatedAt = now,
                audioFilePath = path.takeIf { event.mimeType == "audio/mpeg" },
                audioIsZip = event.mimeType == "application/zip" &&
                    event.fileName.endsWith(".mp3.zip", ignoreCase = true)
            )
        } else {
            require(
                transfer.direction == "RECEIVE" &&
                    transfer.remoteIdentityId == event.senderIdentityId &&
                    transfer.remoteDeviceId == event.senderDeviceId &&
                    transfer.fileSize == event.fileSize &&
                    transfer.fileSha256 == event.fileSha256 &&
                    transfer.conversationId == conversation.id
            ) { "Los metadatos de reanudación no coinciden." }
            if (
                transfer.state != "COMPLETE" &&
                !requireNotNull(fileTransferFiles).fileFor(transfer).isFile
            ) {
                val files = requireNotNull(fileTransferFiles)
                val path = files.createReceiverFile(
                    server,
                    accountId,
                    event.transferId,
                    event.fileSize,
                    conversation.id
                )
                store.clearFileTransferChunks(transfer.transferId)
                transfer = transfer.copy(
                    privatePath = path,
                    state = "RECEIVING",
                    updatedAt = System.currentTimeMillis()
                )
            }
        }
        val currentTransfer = requireNotNull(transfer)
        store.saveFileTransfer(currentTransfer)
        recordFileTransferDiagnostic(
            transfer = currentTransfer,
            stage = "OFFER_RECEIVED",
            detail = "Oferta recibida: resume=${event.resume}, " +
                "chunks=${event.totalChunks}, chunk_size=${event.chunkSize}."
        )
        val accepted = JSONObject().put("type", "file_transfer_accept")
            .put("transfer_id", currentTransfer.transferId)
            .put("sender_identity_id", event.senderIdentityId)
            .put("received_chunks", JSONArray(store.fileTransferChunks(currentTransfer.transferId)))
        check(realtimeClient?.sendFileTransferControl(accepted) == true) {
            "No se pudo aceptar la transferencia."
        }
        recordFileTransferDiagnostic(
            transfer = currentTransfer,
            stage = "ACCEPT_SENT",
            detail = "La oferta fue aceptada localmente y el ACK de aceptación se encoló."
        )
        val durableChunks = store.fileTransferChunks(currentTransfer.transferId)
        if (durableChunks.size == currentTransfer.totalChunks) {
            if (requireNotNull(fileTransferFiles).verify(currentTransfer)) {
                if (completeIncomingTransfer(store, currentTransfer)) {
                    realtimeClient?.sendFileTransferControl(
                        JSONObject().put("type", "file_transfer_complete")
                            .put("transfer_id", currentTransfer.transferId)
                            .put("file_sha256", currentTransfer.fileSha256)
                    )
                }
            } else {
                updateFileTransfer(currentTransfer, "ERROR")
                sendFileTransferError(
                    currentTransfer.transferId,
                    "file_hash_mismatch",
                    "El archivo guardado no coincide con su SHA-256."
                )
            }
        }
        refreshFileTransfers(currentTransfer.conversationId, server, accountId, store)
    }

    private fun completeReceivedAudio(
        store: SqlCipherChatStore,
        transfer: LocalFileTransfer
    ): LocalFileTransfer {
        if (!transfer.mimeType.equals("audio/mpeg", true) && !transfer.audioIsZip) return transfer
        if (transfer.audioDurationMs != null && transfer.audioFilePath != null) return transfer

        val files = requireNotNull(fileTransferFiles)
        val audioMetadata: Mp3AudioMetadata
        val audioPath: String
        if (transfer.audioIsZip) {
            val output = files.createAudioOutput(
                transfer.serverOrigin,
                transfer.localAccountId,
                transfer.transferId,
                transfer.conversationId
            )
            audioMetadata = Mp3TransferProcessor.extractMp3(files.fileFor(transfer), output)
            audioPath = output.name
        } else {
            val source = files.fileFor(transfer)
            audioMetadata = Mp3TransferProcessor.inspect(source).copy(
                fileSize = transfer.fileSize,
                sha256 = transfer.fileSha256
            )
            audioPath = transfer.privatePath
        }
        val completed = transfer.copy(
            audioFilePath = audioPath,
            audioFileSize = audioMetadata.fileSize,
            audioDurationMs = audioMetadata.durationMs,
            audioBitrate = audioMetadata.bitrate,
            audioSampleRate = audioMetadata.sampleRate,
            audioChannelCount = audioMetadata.channelCount,
            audioFileSha256 = audioMetadata.sha256
        )
        store.saveFileTransfer(completed)
        return completed
    }

    private fun completeIncomingTransfer(
        store: SqlCipherChatStore,
        transfer: LocalFileTransfer
    ): Boolean = try {
        updateFileTransfer(completeReceivedAudio(store, transfer), "COMPLETE")
        true
    } catch (exception: Exception) {
        val reason = exception.message ?: "El archivo de audio recibido no es válido."
        recordFileTransferDiagnostic(
            transfer = transfer,
            stage = "VALIDATE_RECEIVED_MEDIA",
            detail = reason,
            state = "ERROR",
            exception = exception
        )
        updateFileTransfer(
            transfer.copy(audioFilePath = null),
            "ERROR",
            "El archivo llegó, pero falló su validación/extracción de audio."
        )
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { fileTransferFiles?.delete(transfer) }
                .onFailure { Log.w(TAG, "No se pudo limpiar el MP3 no válido.", it) }
            runCatching { store.clearFileTransferChunks(transfer.transferId) }
                .onFailure { Log.w(TAG, "No se pudieron limpiar los fragmentos MP3 inválidos.", it) }
        }
        _messageSendError.value = reason
        sendFileTransferError(transfer.transferId, "invalid_audio", reason)
        Log.w(TAG, "No se pudo validar o extraer el MP3 recibido.", exception)
        false
    }

    private fun cleanupCancelledTransfer(transfer: LocalFileTransfer) {
        viewModelScope.launch(Dispatchers.IO) {
            fileTransferSendMutex.withLock {
                try {
                    requireNotNull(fileTransferFiles).delete(transfer)
                    requireNotNull(chatStore).clearFileTransferChunks(transfer.transferId)
                    _fileTransferProgress.update { it - transfer.transferId }
                } catch (exception: Exception) {
                    _messageSendError.value =
                        exception.message ?: "No se pudo limpiar la transferencia cancelada."
                    Log.w(TAG, "No se pudo limpiar la transferencia cancelada.", exception)
                }
            }
        }
    }

    private fun receiveFileChunk(store: SqlCipherChatStore, accountId: String, frame: ByteArray) {
        try {
            val chunk = FileTransferProtocol.decodeChunk(frame)
            val transfer = findCurrentTransfer(store, accountId, chunk.transferId) ?: return
            require(transfer.direction == "RECEIVE")
            require(chunk.chunkIndex in 0 until transfer.totalChunks)
            val savedHash = store.fileTransferChunkHash(transfer.transferId, chunk.chunkIndex)
            require(savedHash == null || savedHash == chunk.sha256) { "El bloque duplicado no coincide." }
            if (savedHash == null) {
                requireNotNull(fileTransferFiles).writeChunk(transfer, chunk.chunkIndex, chunk.payload)
                store.saveFileTransferChunk(transfer.transferId, chunk.chunkIndex, chunk.sha256)
            }
            val ack = JSONObject().put("type", "file_chunk_ack")
                .put("transfer_id", transfer.transferId)
                .put("chunk_index", chunk.chunkIndex)
                .put("chunk_sha256", chunk.sha256)
            check(realtimeClient?.sendFileTransferControl(ack) == true)
            val receivedCount = store.fileTransferChunkCount(transfer.transferId)
            _fileTransferProgress.update { it + (transfer.transferId to receivedCount) }
            if (receivedCount == transfer.totalChunks) {
                requireNotNull(fileTransferFiles).verify(transfer).also {
                    require(it) { "La verificación SHA-256 del archivo falló." }
                }
                if (completeIncomingTransfer(store, transfer)) {
                    realtimeClient?.sendFileTransferControl(
                        JSONObject().put("type", "file_transfer_complete")
                            .put("transfer_id", transfer.transferId)
                            .put("file_sha256", transfer.fileSha256)
                    )
                }
                refreshFileTransfers(transfer.conversationId, transfer.serverOrigin, accountId, store)
            }
        } catch (exception: Exception) {
            Log.w(TAG, "Se rechazó un bloque de archivo.", exception)
            FileTransferProtocol.transferIdOrNull(frame)?.let { transferId ->
                sendFileTransferError(transferId, "invalid_chunk", exception.message ?: "Bloque no válido.")
                findCurrentTransfer(store, accountId, transferId)?.let {
                    if (it.direction == "RECEIVE") {
                        recordFileTransferDiagnostic(
                            transfer = it,
                            stage = "RECEIVE_CHUNK_FAILED",
                            detail = "Se rechazó un fragmento recibido.",
                            state = "ERROR",
                            exception = exception
                        )
                        updateFileTransfer(
                            it,
                            "ERROR",
                            "Se rechazó un fragmento: ${exception.message ?: exception.javaClass.simpleName}"
                        )
                    }
                }
            }
        }
    }

    private suspend fun sendMoreFileChunks(store: SqlCipherChatStore, transfer: LocalFileTransfer) {
        fileTransferSendMutex.withLock {
            val acked = acknowledgedFileChunks.getOrPut(transfer.transferId) {
                ConcurrentHashMap.newKeySet<Int>().also {
                    it.addAll(store.fileTransferChunks(transfer.transferId))
                }
            }

            val inFlight = inFlightFileChunks.getOrPut(transfer.transferId) { ConcurrentHashMap.newKeySet() }
            var nextIndex = nextFileChunkIndex[transfer.transferId] ?: 0
            while (
                nextIndex < transfer.totalChunks &&
                inFlight.size < FileTransferFiles.MAX_IN_FLIGHT
            ) {
                if (nextIndex in acked || nextIndex in inFlight) {
                    nextIndex++
                    continue
                }
                val index = nextIndex
                val data = requireNotNull(fileTransferFiles).readChunk(transfer, index)
                val frame = FileTransferProtocol.encodeChunk(transfer.transferId, index, data)
                inFlight += index
                if (realtimeClient?.sendFileTransferFrame(frame) == true) {
                    nextIndex++
                } else {
                    inFlight -= index
                    updateFileTransfer(
                        transfer,
                        "PENDING",
                        "No se pudo encolar el frame binario $index; la conexión puede no estar lista."
                    )
                    break
                }
            }
            nextFileChunkIndex[transfer.transferId] = nextIndex
            _fileTransferProgress.update {
                it + (transfer.transferId to acked.size)
            }
            if (acked.size == transfer.totalChunks && inFlight.isEmpty()) {
                updateFileTransfer(
                    transfer,
                    "WAITING_COMPLETION",
                    "Todos los fragmentos tienen ACK; esperando confirmación de finalización."
                )
            }
        }
    }

    private fun resumePendingFileTransfers() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val store = requireNotNull(chatStore)
                val accountId = activeAccountId ?: return@launch
                val server = realtimeServerUrl ?: return@launch
                store.fileTransfers(server, accountId)
                    .filter {
                        it.direction == "SEND" &&
                            it.state in setOf("PENDING", "OFFERED", "SENDING", "WAITING_COMPLETION")
                    }
                    .forEach { transfer ->
                        sendFileTransferStart(transfer, resume = transfer.state != "PENDING")
                    }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (exception: Exception) {
                Log.w(TAG, "No se pudieron reanudar las transferencias pendientes.", exception)
            }
        }
    }

    private fun sendFileTransferError(transferId: String, code: String, message: String) {
        realtimeClient?.sendFileTransferControl(
            JSONObject().put("type", "file_transfer_error")
                .put("transfer_id", transferId).put("code", code).put("message", message)
        )
    }

    private fun ByteArray.sha256Hex(): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(this)
            .joinToString("") { "%02x".format(it) }

    suspend fun loadImageStorageItems(conversationId: String): List<StoredImageAttachment> {
        val store = requireNotNull(chatStore) { "El almacenamiento local no está disponible." }
        val accountId = requireNotNull(activeAccountId) { "No hay una cuenta activa." }
        return withContext(Dispatchers.IO) {
            store.imageAttachments(conversationId, accountId)
        }
    }

    fun loadStickers(conversationId: String) {
        val accountId = activeAccountId ?: return
        activeStickerConversationId = conversationId
        _localStickers.value = emptyList()
        _stickerLibraryError.value = null
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val stickers = requireNotNull(chatStore)
                    .stickersForConversation(conversationId, accountId)
                if (
                    activeAccountId == accountId &&
                    activeStickerConversationId == conversationId
                ) {
                    _localStickers.value = stickers
                }
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                Log.w(TAG, "No se pudo cargar la biblioteca local de stickers.", exception)
                if (
                    activeAccountId == accountId &&
                    activeStickerConversationId == conversationId
                ) {
                    _stickerLibraryError.value =
                        exception.message ?: "No se pudieron cargar los stickers."
                }
            }
        }
    }

    fun saveSticker(conversationId: String, image: StickerImage) {
        val accountId = activeAccountId ?: return
        viewModelScope.launch(Dispatchers.IO) {
            var filePath: String? = null
            var packServerOrigin: String? = null
            if (
                activeAccountId == accountId &&
                activeStickerConversationId == conversationId
            ) {
                _stickerLibraryError.value = null
            }
            try {
                val store = requireNotNull(chatStore)
                val fileManager = requireNotNull(mediaFileManager) {
                    "El almacenamiento local de stickers no está disponible."
                }
                val pack = store.getOrCreateDefaultStickerPack(conversationId, accountId)
                packServerOrigin = pack.serverOrigin
                val stickerId = UUID.randomUUID().toString()
                filePath = fileManager.savePackSticker(
                    pack.serverOrigin,
                    accountId,
                    pack.id,
                    stickerId,
                    image.bytes
                )
                val sticker = store.saveStickerAsset(
                    conversationId = conversationId,
                    localAccountId = accountId,
                    packId = pack.id,
                    stickerId = stickerId,
                    filePath = filePath,
                    image = image
                )
                if (
                    activeAccountId == accountId &&
                    activeStickerConversationId == conversationId
                ) {
                    _localStickers.update { current ->
                        listOf(sticker) + current.filterNot { it.id == sticker.id }
                    }
                }
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                if (filePath != null && packServerOrigin != null) {
                    try {
                        requireNotNull(mediaFileManager).deleteSticker(
                            packServerOrigin,
                            accountId,
                            filePath
                        )
                    } catch (cleanupException: Exception) {
                        Log.e(TAG, "No se pudo limpiar un archivo de sticker incompleto.", cleanupException)
                    }
                }
                Log.w(TAG, "No se pudo guardar el sticker local.", exception)
                if (
                    activeAccountId == accountId &&
                    activeStickerConversationId == conversationId
                ) {
                    _stickerLibraryError.value =
                        exception.message ?: "No se pudo guardar el sticker."
                }
            }
        }
    }

    fun sendSticker(conversationId: String, stickerId: String) {
        val accountId = activeAccountId ?: return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val store = requireNotNull(chatStore)
                val sticker = store.stickerForConversation(
                    conversationId,
                    accountId,
                    stickerId
                ) ?: error("El sticker ya no está disponible en esta cuenta.")
                val bytes = requireNotNull(mediaFileManager) {
                    "El almacenamiento local de stickers no está disponible."
                }.readSticker(sticker.serverOrigin, accountId, sticker.filePath)
                require(ChatMessagePayload.sha256(bytes) == sticker.sha256) {
                    "El archivo local del sticker no coincide con su hash."
                }
                val payload = ChatMessagePayload.encodeSticker(
                    bytes,
                    sticker.format,
                    sticker.width,
                    sticker.height
                )
                if (activeAccountId != accountId) return@launch
                sendPayload(
                    conversationId = conversationId,
                    displayText = ChatMessagePayload.STICKER_PLACEHOLDER,
                    payload = payload,
                    storedPayload = ChatMessagePayload.stickerReference(sticker.id),
                    sticker = sticker
                )
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                Log.w(TAG, "No se pudo preparar el sticker para enviar.", exception)
                if (activeAccountId == accountId && activeConversationId == conversationId) {
                    _messageSendError.value =
                        exception.message ?: "No se pudo preparar el sticker para enviar."
                }
            }
        }
    }

    fun loadGifs(conversationId: String) {
        val accountId = activeAccountId ?: return
        activeGifConversationId = conversationId
        _localGifs.value = emptyList()
        _gifLibraryError.value = null
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val gifs = requireNotNull(chatStore)
                    .gifsForConversation(conversationId, accountId)
                if (
                    activeAccountId == accountId &&
                    activeGifConversationId == conversationId
                ) {
                    _localGifs.value = gifs
                }
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                Log.w(TAG, "No se pudo cargar la biblioteca local de GIFs.", exception)
                if (
                    activeAccountId == accountId &&
                    activeGifConversationId == conversationId
                ) {
                    _gifLibraryError.value =
                        exception.message ?: "No se pudieron cargar los GIFs."
                }
            }
        }
    }

    fun saveGif(conversationId: String, image: GifImage) {
        val accountId = activeAccountId ?: return
        viewModelScope.launch(Dispatchers.IO) {
            var filePath: String? = null
            var serverOrigin: String? = null
            if (
                activeAccountId == accountId &&
                activeGifConversationId == conversationId
            ) {
                _gifLibraryError.value = null
            }
            try {
                val store = requireNotNull(chatStore)
                val fileManager = requireNotNull(mediaFileManager) {
                    "El almacenamiento local de GIFs no está disponible."
                }
                val resolvedServerOrigin =
                    store.conversationServerOrigin(conversationId, accountId)
                serverOrigin = resolvedServerOrigin
                val gifId = UUID.randomUUID().toString()
                val resolvedFilePath = fileManager.saveGif(
                    resolvedServerOrigin,
                    accountId,
                    gifId,
                    image.bytes
                )
                filePath = resolvedFilePath
                val gif = store.saveGifAsset(
                    conversationId,
                    accountId,
                    gifId,
                    resolvedFilePath,
                    image
                )
                if (
                    activeAccountId == accountId &&
                    activeGifConversationId == conversationId
                ) {
                    _localGifs.update { current ->
                        listOf(gif) + current.filterNot { it.id == gif.id }
                    }
                }
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                val cleanupPath = filePath
                val cleanupServerOrigin = serverOrigin
                if (cleanupPath != null && cleanupServerOrigin != null) {
                    try {
                        requireNotNull(mediaFileManager).deleteGif(
                            cleanupServerOrigin,
                            accountId,
                            cleanupPath
                        )
                    } catch (cleanupException: Exception) {
                        Log.e(TAG, "No se pudo limpiar un archivo GIF incompleto.", cleanupException)
                    }
                }
                Log.w(TAG, "No se pudo guardar el GIF local.", exception)
                if (
                    activeAccountId == accountId &&
                    activeGifConversationId == conversationId
                ) {
                    _gifLibraryError.value =
                        exception.message ?: "No se pudo guardar el GIF."
                }
            }
        }
    }

    fun sendGif(conversationId: String, gifId: String) {
        val accountId = activeAccountId ?: return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val store = requireNotNull(chatStore)
                val gif = store.gifForConversation(conversationId, accountId, gifId)
                    ?: error("El GIF ya no está disponible en esta cuenta.")
                val bytes = requireNotNull(mediaFileManager) {
                    "El almacenamiento local de GIFs no está disponible."
                }.readGif(gif.serverOrigin, accountId, gif.filePath)
                require(bytes.size.toLong() == gif.sizeBytes) {
                    "El tamaño del archivo local del GIF no coincide."
                }
                require(ChatMessagePayload.sha256(bytes) == gif.sha256) {
                    "El archivo local del GIF no coincide con su hash."
                }
                val payload = ChatMessagePayload.encodeGif(bytes)
                if (activeAccountId != accountId) return@launch
                sendPayload(
                    conversationId = conversationId,
                    displayText = ChatMessagePayload.GIF_PLACEHOLDER,
                    payload = payload,
                    storedPayload = ChatMessagePayload.gifReference(gif.id),
                    gif = gif
                )
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                Log.w(TAG, "No se pudo preparar el GIF para enviar.", exception)
                if (activeAccountId == accountId && activeConversationId == conversationId) {
                    _messageSendError.value =
                        exception.message ?: "No se pudo preparar el GIF para enviar."
                }
            }
        }
    }

    suspend fun loadGifAsset(conversationId: String, gifId: String): ByteArray? {
        val store = requireNotNull(chatStore) { "El almacenamiento local no está disponible." }
        val accountId = requireNotNull(activeAccountId) { "No hay una cuenta activa." }
        return withContext(Dispatchers.IO) {
            try {
                val gif = store.gifForConversation(conversationId, accountId, gifId)
                    ?: return@withContext null
                val bytes = requireNotNull(mediaFileManager) {
                    "El almacenamiento local de GIFs no está disponible."
                }.readGif(gif.serverOrigin, accountId, gif.filePath)
                require(bytes.size.toLong() == gif.sizeBytes) {
                    "El tamaño del GIF local no coincide."
                }
                require(ChatMessagePayload.sha256(bytes) == gif.sha256) {
                    "El archivo GIF local no coincide con su hash."
                }
                bytes
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                Log.w(TAG, "No se pudo cargar un GIF de la biblioteca.", exception)
                if (
                    activeAccountId == accountId &&
                    activeGifConversationId == conversationId
                ) {
                    _gifLibraryError.value = exception.message ?: "No se pudo cargar el GIF."
                }
                null
            }
        }
    }

    suspend fun loadGifAttachment(messageId: String): ByteArray? {
        val accountId = requireNotNull(activeAccountId) { "No hay una cuenta activa." }
        return withContext(Dispatchers.IO) {
            try {
                val attachment = requireNotNull(chatStore).messageGif(messageId, accountId)
                    ?: return@withContext null
                val bytes = requireNotNull(mediaFileManager) {
                    "El almacenamiento local de GIFs no está disponible."
                }.readGif(attachment.serverOrigin, accountId, attachment.filePath)
                require(bytes.size.toLong() == attachment.sizeBytes) {
                    "El tamaño del archivo GIF local no coincide."
                }
                require(ChatMessagePayload.sha256(bytes) == attachment.sha256) {
                    "El hash del archivo GIF local no coincide."
                }
                ChatMessagePayload.gifDimensions(bytes)
                bytes
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                Log.w(TAG, "No se pudo cargar un GIF de la conversación.", exception)
                null
            }
        }
    }

    suspend fun loadStickerAsset(conversationId: String, stickerId: String): ByteArray? {
        val store = requireNotNull(chatStore) { "El almacenamiento local no está disponible." }
        val accountId = requireNotNull(activeAccountId) { "No hay una cuenta activa." }
        return withContext(Dispatchers.IO) {
            try {
                val sticker = store.stickerForConversation(conversationId, accountId, stickerId)
                    ?: return@withContext null
                val bytes = requireNotNull(mediaFileManager) {
                    "El almacenamiento local de stickers no está disponible."
                }.readSticker(sticker.serverOrigin, accountId, sticker.filePath)
                require(ChatMessagePayload.sha256(bytes) == sticker.sha256) {
                    "El archivo local del sticker no coincide con su hash."
                }
                bytes
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                Log.w(TAG, "No se pudo cargar un sticker de la biblioteca.", exception)
                if (
                    activeAccountId == accountId &&
                    activeStickerConversationId == conversationId
                ) {
                    _stickerLibraryError.value =
                        exception.message ?: "No se pudo cargar el sticker."
                }
                null
            }
        }
    }

    suspend fun loadStickerAttachment(messageId: String): ByteArray? {
        val accountId = requireNotNull(activeAccountId) { "No hay una cuenta activa." }
        return withContext(Dispatchers.IO) {
            try {
                val attachment = requireNotNull(chatStore).messageSticker(messageId, accountId)
                    ?: return@withContext null
                val bytes = requireNotNull(mediaFileManager) {
                    "El almacenamiento local de stickers no está disponible."
                }.readSticker(
                    attachment.serverOrigin,
                    accountId,
                    attachment.filePath
                )
                require(bytes.size.toLong() == attachment.sizeBytes) {
                    "El tamaño del archivo local del sticker no coincide."
                }
                require(ChatMessagePayload.sha256(bytes) == attachment.sha256) {
                    "El hash del archivo local del sticker no coincide."
                }
                bytes
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                Log.w(TAG, "No se pudo cargar un sticker de la conversación.", exception)
                null
            }
        }
    }

    suspend fun deleteImageMessages(conversationId: String, messageIds: List<String>) {
        val store = requireNotNull(chatStore) { "El almacenamiento local no está disponible." }
        val accountId = requireNotNull(activeAccountId) { "No hay una cuenta activa." }
        messagesJob?.cancel()
        messagesRevision += 1
        val refreshed = withContext(Dispatchers.IO) {
            store.deleteImageMessages(conversationId, messageIds, accountId)
            store.messages(conversationId, accountId) to
                visibleConversations(store, accountId)
        }
        if (activeAccountId == accountId) {
            if (activeConversationId == conversationId) _messages.value = refreshed.first
            _conversations.value = refreshed.second
        }
    }

    suspend fun deleteMessageLocally(conversationId: String, messageId: String) {
        val store = requireNotNull(chatStore) { "El almacenamiento local no está disponible." }
        val accountId = requireNotNull(activeAccountId) { "No hay una cuenta activa." }
        require(store.conversations(accountId).any { it.id == conversationId && !it.group }) {
            "La conversación no está disponible para eliminar mensajes."
        }
        withContext(Dispatchers.IO) {
            val sticker = store.messageSticker(messageId, accountId)
            val gif = store.messageGif(messageId, accountId)
            store.deleteMessageLocally(conversationId, messageId, accountId)
            sticker?.takeIf { it.filePath.startsWith("received/") }?.let {
                requireNotNull(mediaFileManager).deleteSticker(
                    it.serverOrigin,
                    accountId,
                    it.filePath
                )
            }
            gif?.takeIf { it.filePath.startsWith("received/") }?.let {
                requireNotNull(mediaFileManager).deleteGif(
                    it.serverOrigin,
                    accountId,
                    it.filePath
                )
            }
        }
        refreshActiveConversation(store, accountId)
    }

    suspend fun deleteMessageForEveryone(conversationId: String, messageId: String) {
        val store = requireNotNull(chatStore) { "El almacenamiento local no está disponible." }
        val accountId = requireNotNull(activeAccountId) { "No hay una cuenta activa." }
        require(!realtimeSessionToken.isNullOrBlank()) {
            "La sesión Realtime no está disponible."
        }
        val conversation = store.conversations(accountId)
            .firstOrNull { it.id == conversationId && !it.group }
            ?: error("La conversación directa no está disponible.")
        val message = store.messages(conversationId, accountId)
            .firstOrNull { it.id == messageId }
            ?: error("El mensaje ya no existe en este chat.")
        require(message.isMine && !message.isDeletedForEveryone) {
            "Solo puedes eliminar para todos un mensaje que enviaste."
        }
        require(System.currentTimeMillis() - message.clientCreatedAt in 0..MESSAGE_DELETE_WINDOW_MILLIS) {
            "El plazo de 60 horas para eliminar este mensaje ya terminó."
        }
        val peerIdentityId = requireNotNull(conversation.peerIdentityId) {
            "No se encontró la identidad de la otra persona."
        }
        val client = requireNotNull(realtimeClient) {
            "La conexión Realtime no está disponible."
        }
        _messageDeletionError.value = null
        earlyMessageDeletionConfirmations.remove(messageId)
        pendingMessageDeletions[messageId] = PendingMessageDeletion(
            conversationId = conversationId,
            peerIdentityId = peerIdentityId,
            clientCreatedAt = message.clientCreatedAt
        )
        updateMessageDeletionDiagnostic(
            messageId = messageId,
            peerIdentityId = peerIdentityId,
            status = "WAITING",
            detail = "Solicitud enviada; esperando confirmación del dispositivo receptor.",
            force = true
        )
        if (!client.deleteMessageForEveryone(
                messageId = messageId,
                conversationId = conversationId,
                recipientIdentityId = peerIdentityId,
                clientCreatedAt = message.clientCreatedAt
            )
        ) {
            pendingMessageDeletions.remove(messageId)
            updateMessageDeletionDiagnostic(
                messageId,
                peerIdentityId,
                "FAILED",
                "No se pudo poner la solicitud en la conexión Realtime."
            )
            error("No se pudo enviar la solicitud de eliminación por Realtime.")
        }
    }

    private fun updateMessageDeletionDiagnostic(
        messageId: String,
        peerIdentityId: String?,
        status: String,
        detail: String,
        force: Boolean = false
    ) {
        val diagnostic = MessageDeletionDiagnostic(
            messageId = messageId,
            peerIdentityId = peerIdentityId,
            status = status,
            detail = detail,
            updatedAt = System.currentTimeMillis()
        )
        _messageDeletionDiagnostics.update { diagnostics ->
            val current = diagnostics.firstOrNull { it.messageId == messageId }
            if (!force && current != null &&
                deletionDiagnosticStatusRank(current.status) > deletionDiagnosticStatusRank(status)
            ) {
                return@update diagnostics
            }
            (listOf(diagnostic) + diagnostics.filterNot { it.messageId == messageId })
                .take(MAX_MESSAGE_DELETION_DIAGNOSTICS)
        }
    }

    private fun deletionDiagnosticStatusRank(status: String): Int = when (status) {
        "WAITING" -> 0
        "RELAYED", "CONFIRMATION_SENT" -> 1
        "OFFLINE", "FAILED" -> 2
        "CONFIRMED" -> 3
        else -> 1
    }

    fun clearMessageDeletionDiagnostics() {
        _messageDeletionDiagnostics.value = emptyList()
    }

    private suspend fun applyDeletionToLocalMessage(
        store: SqlCipherChatStore,
        accountId: String,
        conversationId: String,
        messageId: String,
        senderIdentityId: String,
        senderDeviceId: String,
        clientCreatedAt: Long,
        deletedAt: Long,
        isMine: Boolean
    ) {
        val sticker = store.messageSticker(messageId, accountId)
        val gif = store.messageGif(messageId, accountId)
        store.applyMessageDeletion(
            messageId = messageId,
            conversationId = conversationId,
            localAccountId = accountId,
            senderIdentityId = senderIdentityId,
            senderDeviceId = senderDeviceId,
            clientCreatedAt = clientCreatedAt,
            deletedAt = deletedAt,
            isMine = isMine
        )
        sticker?.takeIf { it.filePath.startsWith("received/") }?.let {
            requireNotNull(mediaFileManager).deleteSticker(
                it.serverOrigin,
                accountId,
                it.filePath
            )
        }
        gif?.takeIf { it.filePath.startsWith("received/") }?.let {
            requireNotNull(mediaFileManager).deleteGif(
                it.serverOrigin,
                accountId,
                it.filePath
            )
        }
        refreshActiveConversation(store, accountId)
    }

    private suspend fun handleMessageDeletedEvent(
        store: SqlCipherChatStore,
        accountId: String,
        event: RealtimeInboundEvent.MessageDeleted
    ) {
        val ownIdentityId = localIdentityId ?: return
        val senderIsLocal = event.senderIdentityId == ownIdentityId
        if (!senderIsLocal && event.recipientIdentityId != ownIdentityId) return
        if (senderIsLocal && event.recipientIdentityId == ownIdentityId) return

        val peerIdentityId = if (senderIsLocal) {
            event.recipientIdentityId
        } else {
            event.senderIdentityId
        }
        var conversation = store.conversationForPeerIdentity(accountId, peerIdentityId)
        if (conversation == null) {
            synchronizeRealtimeRoutes()
            conversation = store.conversationForPeerIdentity(accountId, peerIdentityId)
        }
        if (conversation == null || conversation.group) {
            updateMessageDeletionDiagnostic(
                event.messageId,
                peerIdentityId,
                "FAILED",
                "No se encontró el chat directo correspondiente a la identidad del otro dispositivo."
            )
            if (!senderIsLocal) sendMessageDeletionConfirmation(event, "conversation_not_found")
            return
        }

        if (event.deletedAt < event.clientCreatedAt ||
            event.deletedAt - event.clientCreatedAt > MESSAGE_DELETE_WINDOW_MILLIS
        ) {
            updateMessageDeletionDiagnostic(
                event.messageId,
                peerIdentityId,
                "FAILED",
                "La solicitud recibida tiene una fecha inválida o supera las 60 horas."
            )
            if (!senderIsLocal) sendMessageDeletionConfirmation(event, "expired")
            return
        }

        if (senderIsLocal) {
            val localMessage = store.messages(conversation.id, accountId)
                .firstOrNull { it.id == event.messageId }
            if (localMessage != null &&
                (!localMessage.isMine || localMessage.clientCreatedAt != event.clientCreatedAt)
            ) {
                updateMessageDeletionDiagnostic(
                    event.messageId,
                    peerIdentityId,
                    "FAILED",
                    "El mensaje local no coincide con la solicitud enviada."
                )
                return
            }
            val current = _messageDeletionDiagnostics.value
                .firstOrNull { it.messageId == event.messageId }
            if (current?.status !in setOf("CONFIRMED", "OFFLINE", "FAILED")) {
                val pending = pendingMessageDeletions[event.messageId]
                if (pending == null) {
                    pendingMessageDeletions.putIfAbsent(
                        event.messageId,
                        PendingMessageDeletion(
                            conversationId = conversation.id,
                            peerIdentityId = peerIdentityId,
                            clientCreatedAt = event.clientCreatedAt,
                            deletedAt = event.deletedAt
                        )
                    )
                } else if (pending.peerIdentityId != peerIdentityId ||
                    pending.clientCreatedAt != event.clientCreatedAt
                ) {
                    updateMessageDeletionDiagnostic(
                        event.messageId,
                        peerIdentityId,
                        "FAILED",
                        "El eco del evento no coincide con la solicitud local pendiente."
                    )
                    pendingMessageDeletions.remove(event.messageId, pending)
                    return
                } else {
                    pending.deletedAt = event.deletedAt
                }
                earlyMessageDeletionConfirmations.remove(event.messageId)?.let {
                    handleMessageDeletionConfirmation(store, accountId, it)
                }
            }
            val latest = _messageDeletionDiagnostics.value
                .firstOrNull { it.messageId == event.messageId }
            if (latest?.status !in setOf("CONFIRMED", "OFFLINE", "FAILED")) {
                updateMessageDeletionDiagnostic(
                    event.messageId,
                    peerIdentityId,
                    "WAITING",
                    "La solicitud llegó a Realtime; esperando que el dispositivo receptor la aplique."
                )
            }
            return
        }

        try {
            applyDeletionToLocalMessage(
                store = store,
                accountId = accountId,
                conversationId = conversation.id,
                messageId = event.messageId,
                senderIdentityId = event.senderIdentityId,
                senderDeviceId = event.senderDeviceId,
                clientCreatedAt = event.clientCreatedAt,
                deletedAt = event.deletedAt,
                isMine = false
            )
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: Exception) {
            Log.e(TAG, "No se pudo aplicar la eliminación remota.", exception)
            val technicalDetail = buildDeletionFailureDiagnostic(exception)
            if (store.isMessageMarkedDeleted(event.messageId)) {
                updateMessageDeletionDiagnostic(
                    event.messageId,
                    peerIdentityId,
                    "CONFIRMATION_SENT",
                    "El cambio local se guardó, pero falló una tarea secundaria: $technicalDetail"
                )
                sendMessageDeletionConfirmation(event, "deleted", technicalDetail)
                return
            }
            updateMessageDeletionDiagnostic(
                event.messageId,
                peerIdentityId,
                "FAILED",
                "No se pudo aplicar el cambio local: $technicalDetail"
            )
            sendMessageDeletionConfirmation(event, "apply_failed", technicalDetail)
            return
        }

        if (sendMessageDeletionConfirmation(event, "deleted")) {
            updateMessageDeletionDiagnostic(
                event.messageId,
                peerIdentityId,
                "CONFIRMATION_SENT",
                "El mensaje fue marcado como eliminado aquí; la confirmación se puso en cola para el remitente."
            )
        } else {
            updateMessageDeletionDiagnostic(
                event.messageId,
                peerIdentityId,
                "FAILED",
                "El mensaje se eliminó localmente, pero no se pudo enviar la confirmación al remitente."
            )
        }
    }

    private suspend fun handleMessageDeletionConfirmation(
        store: SqlCipherChatStore,
        accountId: String,
        event: RealtimeInboundEvent.MessageDeletionConfirmation
    ) {
        val ownIdentityId = localIdentityId ?: return
        if (event.senderIdentityId != ownIdentityId) return
        val pending = pendingMessageDeletions[event.messageId]
        if (pending == null) {
            if (earlyMessageDeletionConfirmations.size < MAX_MESSAGE_DELETION_DIAGNOSTICS) {
                earlyMessageDeletionConfirmations[event.messageId] = event
            }
            return
        }
        if (pending.peerIdentityId != event.recipientIdentityId ||
            pending.clientCreatedAt != event.clientCreatedAt
        ) {
            Log.w(TAG, "Se ignoró una confirmación que no coincide con la solicitud local.")
            return
        }
        val expectedDeletedAt = pending.deletedAt
        if (expectedDeletedAt != null && expectedDeletedAt != event.deletedAt) {
            Log.w(TAG, "Se ignoró una confirmación con una fecha distinta a la solicitud.")
            return
        }
        pending.deletedAt = event.deletedAt

        val conversation = store.conversationForPeerIdentity(accountId, pending.peerIdentityId)
        if (conversation == null || conversation.group) {
            updateMessageDeletionDiagnostic(
                event.messageId,
                pending.peerIdentityId,
                "FAILED",
                "La confirmación llegó, pero no se encontró el chat directo local."
            )
            pendingMessageDeletions.remove(event.messageId, pending)
            return
        }
        if (event.status != "deleted") {
            val detail = when (event.status) {
                "conversation_not_found" ->
                    "El otro dispositivo no encontró este chat directo."
                "message_mismatch" ->
                    "El otro dispositivo encontró un mensaje con datos distintos."
                "expired" ->
                    "El otro dispositivo rechazó la solicitud porque venció el plazo."
                "apply_failed" ->
                    "El otro dispositivo recibió la solicitud, pero no pudo aplicarla." +
                        (event.diagnostic?.let { " Detalle: $it" } ?: "")
                else -> "El otro dispositivo rechazó la eliminación: ${event.status}."
            }
            updateMessageDeletionDiagnostic(
                event.messageId,
                pending.peerIdentityId,
                "FAILED",
                detail
            )
            pendingMessageDeletions.remove(event.messageId, pending)
            _messageDeletionError.value = detail
            return
        }
        if (event.deletedAt < event.clientCreatedAt ||
            event.deletedAt - event.clientCreatedAt > MESSAGE_DELETE_WINDOW_MILLIS
        ) {
            updateMessageDeletionDiagnostic(
                event.messageId,
                pending.peerIdentityId,
                "FAILED",
                "La confirmación del dispositivo receptor contiene fechas inválidas."
            )
            pendingMessageDeletions.remove(event.messageId, pending)
            return
        }
        val localMessage = store.messages(conversation.id, accountId)
            .firstOrNull { it.id == event.messageId }
        if (localMessage == null || !localMessage.isMine ||
            localMessage.clientCreatedAt != event.clientCreatedAt
        ) {
            updateMessageDeletionDiagnostic(
                event.messageId,
                pending.peerIdentityId,
                "FAILED",
                "La confirmación no coincide con el mensaje original guardado en este dispositivo."
            )
            pendingMessageDeletions.remove(event.messageId, pending)
            return
        }
        try {
            applyDeletionToLocalMessage(
                store = store,
                accountId = accountId,
                conversationId = conversation.id,
                messageId = event.messageId,
                senderIdentityId = ownIdentityId,
                senderDeviceId = localMessage.senderDeviceId ?: localDeviceId.orEmpty(),
                clientCreatedAt = event.clientCreatedAt,
                deletedAt = event.deletedAt,
                isMine = true
            )
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: Exception) {
            Log.e(TAG, "No se pudo aplicar la confirmación de eliminación.", exception)
            updateMessageDeletionDiagnostic(
                event.messageId,
                pending.peerIdentityId,
                "FAILED",
                "La confirmación llegó, pero no se pudo actualizar este dispositivo."
            )
            pendingMessageDeletions.remove(event.messageId, pending)
            return
        }
        updateMessageDeletionDiagnostic(
            event.messageId,
            pending.peerIdentityId,
            "CONFIRMED",
            "El otro dispositivo confirmó que aplicó la eliminación."
        )
        pendingMessageDeletions.remove(event.messageId, pending)
    }

    private fun sendMessageDeletionConfirmation(
        event: RealtimeInboundEvent.MessageDeleted,
        status: String,
        diagnostic: String? = null
    ): Boolean = realtimeClient?.confirmMessageDeletion(
        messageId = event.messageId,
        senderIdentityId = event.senderIdentityId,
        clientCreatedAt = event.clientCreatedAt,
        deletedAt = event.deletedAt,
        status = status,
        diagnostic = diagnostic
    ) ?: false

    private fun buildDeletionFailureDiagnostic(exception: Exception): String =
        "${exception.javaClass.simpleName}: " +
            (exception.message ?: "sin detalle adicional")
                .replace(Regex("[\\r\\n\\t]+"), " ")
                .take(MAX_MESSAGE_DELETION_DIAGNOSTIC_LENGTH)

    private fun sendPayload(
        conversationId: String,
        displayText: String,
        payload: ByteArray,
        storedPayload: ByteArray = payload,
        sticker: LocalSticker? = null,
        gif: LocalGif? = null
    ): Job? {
        val accountId = activeAccountId ?: return null

        return viewModelScope.launch(Dispatchers.IO) {
            var pendingMessageId: String? = null
            var pendingStore: SqlCipherChatStore? = null
            _messageSendError.value = null
            try {
                val store = requireNotNull(chatStore)
                pendingStore = store
                val conversation = store.conversations(accountId)
                    .firstOrNull { it.id == conversationId }
                    ?: return@launch
                ensureLocalRealtimeIdentity()
                val senderDeviceId = localDeviceId ?: "local"
                val createdAt = System.currentTimeMillis()
                val messageId = UUID.randomUUID().toString()
                val senderSequence = store.nextMessageSequence(conversationId, senderDeviceId)
                pendingMessageId = messageId
                val stickerAttachment = sticker?.let {
                    StoredMessageSticker(
                        messageId = messageId,
                        serverOrigin = it.serverOrigin,
                        localAccountId = it.localAccountId,
                        filePath = it.filePath,
                        format = it.format,
                        width = it.width,
                        height = it.height,
                        sha256 = it.sha256,
                        sizeBytes = it.sizeBytes,
                        stickerId = it.id
                    )
                }
                val gifAttachment = gif?.let {
                    StoredMessageGif(
                        messageId = messageId,
                        serverOrigin = it.serverOrigin,
                        localAccountId = it.localAccountId,
                        filePath = it.filePath,
                        width = it.width,
                        height = it.height,
                        sha256 = it.sha256,
                        sizeBytes = it.sizeBytes,
                        gifId = it.id
                    )
                }
                val initialDiagnostic = buildMessageDiagnostic(
                    messageId = messageId,
                    state = "QUEUED",
                    detail = "Mensaje guardado localmente; esperando envío al gateway.",
                    recipientIdentityId = conversation.peerIdentityId,
                    recipientDeviceId = conversation.peerDeviceId
                )
                val inserted = store.saveMessage(
                    messageId = messageId,
                    operationId = messageId,
                    conversationId = conversationId,
                    senderIdentityRef = "local",
                    senderDeviceId = senderDeviceId,
                    createdAt = createdAt,
                    plaintext = displayText,
                    encryptedEnvelope = storedPayload,
                    deliveryState = "PENDING",
                    isMine = true,
                    deliveryDiagnostic = initialDiagnostic,
                    clientCreatedAt = createdAt,
                    senderSequence = senderSequence,
                    pendingEnvelope = storedPayload,
                    stickerAttachment = stickerAttachment,
                    gifAttachment = gifAttachment
                )
                if (!inserted) {
                    Log.w(TAG, "MESSAGE_DUPLICATE_LOCAL message_id=$messageId")
                    if (activeAccountId == accountId) {
                        messagesRevision += 1
                        _messages.value = store.messages(conversationId)
                        _conversations.value = visibleConversations(store, accountId)
                    }
                    return@launch
                }
                try {
                    resumeWebHistorySyncs()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (exception: Exception) {
                    recordHistoryTransferStatus(
                        exception.message ?: "No se pudo reactivar la sincronización con Web."
                    )
                    Log.w(TAG, "No se pudo reactivar la sincronización con Web.", exception)
                }
                messagesRevision += 1
                if (activeAccountId == accountId) {
                    _messages.value = store.messages(conversationId)
                    _conversations.value = visibleConversations(store, accountId)
                }
                Log.i(TAG, "MESSAGE_CREATED message_id=$messageId")
                Log.i(TAG, "MESSAGE_SERIALIZED message_id=$messageId")
                val route = ensureRealtimeRoute(store, conversation, accountId)
                if (route != null) {
                    store.updateDeliveryState(
                        messageId,
                        "SENDING",
                        initialDiagnostic
                    )
                    val client = realtimeClient
                    if (client == null) {
                        store.updateDeliveryState(
                            messageId,
                            "PENDING",
                            buildMessageDiagnostic(
                                messageId,
                                "PENDING",
                                "El cliente Realtime no está disponible.",
                                route.identityId,
                                route.deviceId,
                                "client_unavailable"
                            )
                        )
                        _messageSendError.value =
                            "El cliente Realtime no está disponible."
                    }
                    val result = client?.sendAndAwaitAcknowledgment(
                        messageId = messageId,
                        conversationId = conversationId,
                        recipientIdentityId = route.identityId,
                        recipientDeviceId = route.deviceId,
                        encryptedPayload = Base64.getUrlEncoder().withoutPadding()
                            .encodeToString(payload),
                        clientCreatedAt = createdAt,
                        senderSequence = senderSequence,
                        operationId = messageId
                    )
                    when (result) {
                        is RealtimeSendResult.Acknowledged -> {
                            when (result.status) {
                                "accepted_forwarded", "accepted_queued",
                                "duplicate_accepted" -> {
                                    store.markAccepted(
                                        messageId,
                                        result.acceptedAt ?: createdAt,
                                        buildMessageDiagnostic(
                                            messageId,
                                            "SENT",
                                            "Rust aceptó el paquete y lo envió a la conexión activa.",
                                            route.identityId,
                                            route.deviceId,
                                            result.status
                                        )
                                    )
                                    Log.i(TAG, "MESSAGE_SENT_TO_GATEWAY message_id=$messageId")
                                }
                                "recipient_offline" -> {
                                    store.updateDeliveryState(
                                        messageId,
                                        "PENDING",
                                        buildMessageDiagnostic(
                                            messageId,
                                            "QUEUED",
                                            "El destinatario está desconectado. El mensaje permanece pendiente para reintento.",
                                            route.identityId,
                                            route.deviceId,
                                            result.status
                                        )
                                    )
                                    Log.i(TAG, "MESSAGE_QUEUED_RECIPIENT_OFFLINE message_id=$messageId")
                                }
                                "rejected_invalid", "rejected_unauthorized",
                                "rejected_expired" -> {
                                    store.updateDeliveryState(
                                        messageId,
                                        "FAILED",
                                        buildMessageDiagnostic(
                                            messageId,
                                            "FAILED",
                                            "Rust rechazó el paquete.",
                                            route.identityId,
                                            route.deviceId,
                                            result.status
                                        )
                                    )
                                    Log.w(TAG, "MESSAGE_REJECTED_BY_GATEWAY message_id=$messageId")
                                }
                            }
                        }
                        RealtimeSendResult.NotConnected -> {
                            store.updateDeliveryState(
                                messageId,
                                "PENDING",
                                buildMessageDiagnostic(
                                    messageId,
                                    "PENDING",
                                    "No hay conexión WebSocket; el mensaje espera reintento.",
                                    route.identityId,
                                    route.deviceId,
                                    "not_connected"
                                )
                            )
                            Log.w(TAG, "MESSAGE_RETRY_QUEUED_NO_CONNECTION message_id=$messageId")
                        }
                        RealtimeSendResult.Timeout -> {
                            store.updateDeliveryState(
                                messageId,
                                "PENDING",
                                buildMessageDiagnostic(
                                    messageId,
                                    "PENDING",
                                    "Rust no respondió el ACK dentro de 10 segundos.",
                                    route.identityId,
                                    route.deviceId,
                                    "ack_timeout"
                                )
                            )
                            Log.w(TAG, "MESSAGE_RETRY_QUEUED_ACK_TIMEOUT message_id=$messageId")
                        }
                        null -> {
                            if (client != null) {
                                store.updateDeliveryState(
                                    messageId,
                                    "QUEUED",
                                    buildMessageDiagnostic(
                                        messageId,
                                        "QUEUED",
                                        "Realtime no está disponible.",
                                        route.identityId,
                                        route.deviceId,
                                        "realtime_unavailable"
                                    )
                                )
                                Log.w(
                                    TAG,
                                    "MESSAGE_RETRY_QUEUED_REALTIME_UNAVAILABLE message_id=$messageId"
                                )
                            }
                        }
                    }
                } else {
                        store.updateDeliveryState(
                            messageId,
                            "PENDING",
                            buildMessageDiagnostic(
                                messageId,
                                "PENDING",
                                "No se pudo resolver la ruta del destinatario.",
                                conversation.peerIdentityId,
                                conversation.peerDeviceId,
                                "route_unavailable"
                            )
                        )
                        _messageSendError.value =
                            "No se pudo resolver la ruta del destinatario."
                    }
                if (activeAccountId == accountId) {
                    _messages.value = store.messages(conversationId)
                    _conversations.value = visibleConversations(store, accountId)
                }
            } catch (exception: Exception) {
                val messageId = pendingMessageId
                val store = pendingStore
                if (messageId != null && store != null) {
                    runCatching {
                        store.updateDeliveryState(
                            messageId,
                            "PENDING",
                            buildMessageDiagnostic(
                                messageId,
                                "PENDING",
                                "El envío no pudo completarse; se conserva para reintento.",
                                null,
                                null,
                                "local_error"
                            )
                        )
                    }.onFailure { updateError ->
                        Log.w(
                            TAG,
                            "No se pudo actualizar el estado del mensaje fallido.",
                            updateError
                        )
                    }
                }
                Log.w(TAG, "No se pudo enviar el mensaje.", exception)
                _messageSendError.value =
                    exception.message ?: "No se pudo enviar el mensaje."
                if (activeAccountId == accountId) {
                    runCatching {
                        val currentStore = requireNotNull(chatStore)
                        _messages.value = currentStore.messages(conversationId)
                        _conversations.value = visibleConversations(currentStore, accountId)
                    }.onFailure { refreshError ->
                        Log.w(TAG, "No se pudo refrescar la conversación tras el error.", refreshError)
                    }
                }
            }
        }
    }

    fun configureRealtime(
        serverUrl: String,
        sessionToken: String,
        client: RealtimePresenceClient,
        remoteUserId: String,
        onSessionTokenUpdated: (String) -> Unit = {}
    ) {
        val normalizedServerUrl = ServerConfigStore.normalizeServerUrl(serverUrl)
        if (realtimeServerUrl != normalizedServerUrl || realtimeRemoteUserId != remoteUserId) {
            localIdentityId = null
            localDeviceId = null
            localIdentityRef = null
        }
        realtimeServerUrl = normalizedServerUrl
        realtimeSessionToken = sessionToken
        realtimeClient = client
        realtimeRemoteUserId = remoteUserId
        onRealtimeSessionTokenUpdated = onSessionTokenUpdated
        if (client.status.value.state == RealtimeConnectionState.CONNECTED) {
            onRealtimeConnected()
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                ensureLocalRealtimeIdentity()
                activeAccountId?.let { accountId ->
                    purgeSelfConversations(requireNotNull(chatStore), accountId)
                }
                synchronizeRealtimeRoutes()
                refreshRealtimeMessagePolicy()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (exception: Exception) {
                Log.w(TAG, "No se pudo configurar el servicio Realtime.", exception)
            }
        }
    }

    fun onRealtimeConnected() {
        inFlightFileChunks.clear()
        acknowledgedFileChunks.clear()
        nextFileChunkIndex.clear()
        onlineRecipients.clear()
        flushPendingMessages()
        resumePendingFileTransfers()
        viewModelScope.launch(Dispatchers.IO) {
            try {
                activeAccountId?.let { accountId ->
                    chatStore?.let { refreshActiveConversation(it, accountId) }
                }
                ensureLocalRealtimeIdentity()
                activeAccountId?.let { accountId ->
                    purgeSelfConversations(requireNotNull(chatStore), accountId)
                }
                publishCurrentProfileMetadata()
                if (!publishLocalContactNamesSnapshot(UUID.randomUUID().toString())) {
                    Log.w(TAG, "No se pudo republicar la lista de nombres guardados de contactos.")
                }
                requestKnownContactProfileMetadata()
                resumeLocalHistoryTransfers()
                resumeWebHistorySyncs()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (exception: Exception) {
                Log.w(TAG, "No se pudo sincronizar el estado de perfil al reconectar.", exception)
            }
        }
    }

    fun onLocalProfilePhotoChanged(
        metadata: LocalProfileImageMetadata?,
        isInitialLoad: Boolean
    ) {
        _profilePhotoRevision.update { it + 1 }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                ensureLocalRealtimeIdentity()
                updateLocalProfileManifest(metadata, isInitialLoad)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (exception: Exception) {
                Log.w(TAG, "No se pudo actualizar el manifiesto local de perfil.", exception)
            }
        }
    }

    fun onProfileSharingChanged() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                ensureLocalRealtimeIdentity()
                publishLocalProfilePolicy()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (exception: Exception) {
                Log.w(TAG, "No se pudo actualizar la política de perfil.", exception)
            }
        }
    }

    suspend fun prepareProfileAvatarContacts(
        localAccountId: String,
        serverOrigin: String,
        remoteUserId: String
    ): String? {
        val normalizedServerOrigin = ServerConfigStore.normalizeServerUrl(serverOrigin)
        val store = chatStore ?: return null
        val hasMatchingRealtimeSession =
            realtimeServerUrl == normalizedServerOrigin &&
                realtimeRemoteUserId == remoteUserId &&
                !realtimeSessionToken.isNullOrBlank()
        if (activeAccountId != localAccountId && !hasMatchingRealtimeSession) {
            return withContext(Dispatchers.IO) {
                store.accountIdentityRef(normalizedServerOrigin, remoteUserId)
            }
        }

        ensureLocalRealtimeIdentity()
        val ownerIdentityRef = localIdentityRef
            ?: withContext(Dispatchers.IO) {
                store.accountIdentityRef(normalizedServerOrigin, remoteUserId)
            }
            ?: return null
        withContext(Dispatchers.IO) {
            store.setAccountIdentityRef(
                normalizedServerOrigin,
                remoteUserId,
                ownerIdentityRef
            )
            store.syncProfileAvatarContactsFromChats(ownerIdentityRef, localAccountId)
        }

        if (hasMatchingRealtimeSession) {
            val unresolvedContacts = withContext(Dispatchers.IO) {
                store.profileAvatarContactDiscoveryDiagnostics(ownerIdentityRef, localAccountId)
                    .filter { it.contactIdentityRef == null }
            }
            val conversations = withContext(Dispatchers.IO) {
                store.conversations(localAccountId).associateBy { it.id }
            }
            unresolvedContacts.forEach { diagnostic ->
                val conversation = conversations[diagnostic.conversationId] ?: return@forEach
                try {
                    ensureRealtimeRoute(store, conversation, localAccountId)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (exception: Exception) {
                    Log.w(
                        TAG,
                        "No se pudo resolver el contacto ${diagnostic.remoteUserId} " +
                            "para compartir la foto de perfil.",
                        exception
                    )
                }
            }
            withContext(Dispatchers.IO) {
                store.syncProfileAvatarContactsFromChats(ownerIdentityRef, localAccountId)
            }
        }
        return ownerIdentityRef
    }

    fun onResendProfileAvatarUpdate() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                ensureLocalRealtimeIdentity()
                val store = requireNotNull(chatStore)
                val accountId = requireNotNull(activeAccountId)
                val ownerIdentityRef = requireNotNull(localIdentityRef)
                if (!store.profileAvatarSharingEnabled(accountId, ownerIdentityRef)) {
                    recordProfileAvatarDiagnostic(
                        "reenvio_manual",
                        "omitido",
                        "El uso compartido está desactivado."
                    )
                    return@launch
                }
                if (store.profileAvatarAllowedRecipients(ownerIdentityRef).isEmpty()) {
                    recordProfileAvatarDiagnostic(
                        "reenvio_manual",
                        "omitido",
                        "No hay contactos seleccionados."
                    )
                    return@launch
                }
                recordProfileAvatarDiagnostic(
                    "reenvio_manual",
                    "iniciado",
                    "Se volverán a publicar la política y el manifiesto actuales."
                )
                publishCurrentProfileMetadata()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (exception: Exception) {
                recordProfileAvatarDiagnostic(
                    "reenvio_manual",
                    "error",
                    exception.message ?: exception.javaClass.simpleName
                )
                Log.w(TAG, "No se pudo reenviar la actualización de foto de perfil.", exception)
            }
        }
    }

    suspend fun publishProfileUsername(username: String): Boolean {
        require(username.matches(Regex("^[a-zA-Z0-9_]{3,50}$"))) {
            "El nombre de usuario no tiene un formato válido."
        }
        val accountId = activeAccountId ?: return false
        val ownerIdentityRef = localIdentityRef?.takeIf(String::isNotBlank) ?: return false
        val store = chatStore ?: return false
        val client = realtimeClient ?: return false
        return try {
            val recipients = withContext(Dispatchers.IO) {
                store.syncProfileAvatarContactsFromChats(ownerIdentityRef, accountId)
                store.profileAvatarContacts(ownerIdentityRef)
                    .asSequence()
                    .map { it.identityRef }
                    .filter { it != ownerIdentityRef }
                    .distinct()
                    .toList()
            }
            val sent = client.publishProfileNameUpdate(username, recipients)
            if (!sent) {
                Log.w(TAG, "No se pudo enviar la actualización del nombre por Realtime.")
            }
            sent
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (exception: Exception) {
            Log.w(TAG, "No se pudo publicar la actualización del nombre de usuario.", exception)
            false
        }
    }

    suspend fun syncProfileAfterDeviceLink(username: String): Boolean {
        ensureLocalRealtimeIdentity()
        val avatarMetadataSent = publishCurrentProfileMetadata()
        val usernameSent = publishProfileUsername(username)
        val contactNamesSent = publishLocalContactNamesSnapshot(UUID.randomUUID().toString())
        return avatarMetadataSent && usernameSent && contactNamesSent
    }

    private suspend fun publishLocalContactNamesSnapshot(requestId: String): Boolean {
        val accountId = activeAccountId ?: return false
        val store = chatStore ?: return false
        val ownerIdentityRef = localIdentityRef?.takeIf(String::isNotBlank) ?: return false
        val contacts = withContext(Dispatchers.IO) {
            store.syncProfileAvatarContactsFromChats(ownerIdentityRef, accountId)
            val contactRefsByRoute = store.profileAvatarContacts(ownerIdentityRef)
                .associateBy { "${it.serverOrigin.trimEnd('/')}|${it.remoteUserId}" }
            store.conversations(accountId)
                .asSequence()
                .filterNot { it.group }
                .mapNotNull { conversation ->
                    val identityId = conversation.peerIdentityId
                        ?.takeIf(String::isNotBlank)
                        ?: return@mapNotNull null
                    val serverOrigin = conversation.routeServerOrigin
                        ?.takeIf(String::isNotBlank)
                        ?: return@mapNotNull null
                    val remoteUserId = conversation.remoteUserId
                        ?.takeIf(String::isNotBlank)
                        ?: return@mapNotNull null
                    val profileContact = contactRefsByRoute[
                        "${serverOrigin.trimEnd('/')}|$remoteUserId"
                    ] ?: return@mapNotNull null
                    val localName = conversation.localContactName
                        ?.trim()
                        ?.takeIf(String::isNotBlank)
                    ContactNameEntry(identityId, profileContact.identityRef, localName)
                }
                .distinctBy(ContactNameEntry::contactIdentityId)
                .toList()
        }
        if (contacts.size > 1_000) {
            Log.w(TAG, "No se sincronizaron los nombres locales: se excedió el límite de contactos.")
            return false
        }
        return realtimeClient?.publishContactNamesSnapshot(requestId, contacts) == true
    }

    private suspend fun applyContactNamesSnapshot(
        event: RealtimeInboundEvent.ContactNamesSyncState
    ) {
        val accountId = activeAccountId ?: return
        if (event.ownerIdentityId != localIdentityId) return
        val store = chatStore ?: return
        val namesByIdentity = event.contacts.associate {
            it.contactIdentityId.lowercase() to it.localName
        }
        val updatedConversations = withContext(Dispatchers.IO) {
            store.conversations(accountId)
                .filterNot { it.group }
                .forEach { conversation ->
                    val identityId = conversation.peerIdentityId ?: return@forEach
                    val remoteUserId = conversation.remoteUserId ?: return@forEach
                    val serverOrigin = conversation.routeServerOrigin ?: return@forEach
                    if (identityId.lowercase() !in namesByIdentity) return@forEach
                    val localName = namesByIdentity[identityId.lowercase()]
                    if (conversation.localContactName != localName) {
                        store.saveLocalContactName(
                            localAccountId = accountId,
                            serverOrigin = serverOrigin,
                            remoteUserId = remoteUserId,
                            localName = localName
                        )
                    }
                }
            visibleConversations(store, accountId)
        }
        if (activeAccountId == accountId) _conversations.value = updatedConversations
    }

    fun profileAvatarDiagnosticReport(
        accountId: String,
        ownerIdentityRef: String?
    ): String {
        val store = chatStore
        val sharingEnabled = ownerIdentityRef?.let {
            store?.profileAvatarSharingEnabled(accountId, it)
        } ?: false
        val contacts = ownerIdentityRef?.let {
            store?.profileAvatarContacts(it)
        }.orEmpty()
        val selectedRecipientRefs = contacts
            .filter { it.allowed }
            .map { it.identityRef }
            .toSet()
        val effectiveRecipientRefs = if (sharingEnabled) selectedRecipientRefs else emptySet()
        val policyState = ownerIdentityRef?.let {
            store?.profileAvatarMetadata(it, PROFILE_POLICY)
        }
        val policy = policyState?.let {
            ProfileAvatarProtocol.parsePolicy(JSONObject(it.payloadJson))
        }
        val manifestState = ownerIdentityRef?.let {
            store?.profileAvatarMetadata(it, PROFILE_MANIFEST)
        }
        val manifest = manifestState?.let {
            ProfileAvatarProtocol.parseManifest(JSONObject(it.payloadJson))
        }
        val localPhotoDetails = when {
            realtimeServerUrl == null || realtimeRemoteUserId == null ->
                "unknown (Realtime account unavailable)"
            localProfilePhotoStore == null -> "unknown (photo store unavailable)"
            else -> try {
                localProfilePhotoStore?.metadata(
                    realtimeServerUrl.orEmpty(),
                    realtimeRemoteUserId.orEmpty()
                )?.let { metadata ->
                    "present size_bytes=${metadata.sizeBytes} sha256=${metadata.sha256}"
                } ?: "missing"
            } catch (exception: Exception) {
                "error=${exception.message ?: exception.javaClass.simpleName}"
            }
        }
        val events = synchronized(profileAvatarDiagnosticLock) {
            if (ownerIdentityRef == profileAvatarDiagnosticOwnerIdentityRef) {
                profileAvatarDiagnosticEvents.toList()
            } else {
                emptyList()
            }
        }

        return buildString {
            appendLine("JChat - diagnóstico de compartir foto de perfil")
            appendLine("local_account_id=$accountId")
            appendLine("owner_identity_ref=${ownerIdentityRef ?: "no disponible"}")
            appendLine("compartir_activo=$sharingEnabled")
            appendLine("realtime=${realtimeClient?.status?.value?.state?.name ?: "no conectado"}")
            appendLine("local_photo_file=$localPhotoDetails")
            appendLine("manifest_status=${manifest?.status ?: "missing"}")
            appendLine("manifest_version=${manifest?.avatarVersion ?: "unknown"}")
            appendLine("manifest_update_id=${manifest?.updateId ?: "unknown"}")
            appendLine("manifest_size_bytes=${manifest?.imageSizeBytes ?: "unknown"}")
            appendLine("manifest_sha256=${manifest?.imageSha256?.ifBlank { "none" } ?: "unknown"}")
            appendLine("contacts_total=${contacts.size}")
            appendLine("contacts_selected=${selectedRecipientRefs.size}")
            appendLine("effective_recipients=${effectiveRecipientRefs.size}")
            appendLine("policy_version=${policy?.policyVersion ?: "missing"}")
            appendLine("policy_recipients=${policy?.recipientIdentityRefs?.size ?: "unknown"}")
            appendLine(
                "policy_matches_local=${
                    policy?.let { it.recipientIdentityRefs.toSet() == effectiveRecipientRefs }
                        ?: "unknown"
                }"
            )
            policy?.recipientIdentityRefs?.forEachIndexed { index, recipient ->
                appendLine("policy_recipient_${index + 1}=$recipient")
            }
            appendLine("contactos:")
            if (contacts.isEmpty()) {
                appendLine("- No hay contactos registrados.")
            } else {
                contacts.forEach { contact ->
                    appendLine(
                        "- ${contact.displayName}: selected=${contact.allowed} " +
                            "effective=${contact.identityRef in effectiveRecipientRefs} " +
                            "identity_ref=${contact.identityRef} " +
                            "remote_user_id=${contact.remoteUserId} " +
                            "server_origin=${contact.serverOrigin}"
                    )
                }
            }
            appendLine("eventos_realtime_mas_recientes:")
            if (events.isEmpty()) {
                appendLine("- Aún no se han observado eventos de sincronización en esta sesión.")
            } else {
                events.asReversed().forEach(::appendLine)
            }
            appendLine(
                "nota=accepted confirma que el servidor aceptó la actualización; delivered confirma " +
                    "que Realtime la encaminó al dispositivo conectado. No confirma que la app " +
                    "destinataria la haya mostrado o guardado. duplicate significa que el servidor " +
                    "ya tenía el mismo estado, no que la actualización haya fallado."
            )
        }
    }

    private fun recordProfileAvatarDiagnostic(stage: String, status: String, detail: String) {
        val event = "${Instant.now()} | $stage=$status | $detail"
        synchronized(profileAvatarDiagnosticLock) {
            val currentOwnerIdentityRef = localIdentityRef
            if (profileAvatarDiagnosticOwnerIdentityRef != currentOwnerIdentityRef) {
                profileAvatarDiagnosticEvents.clear()
                pendingProfileAvatarRequests.clear()
                profileAvatarDiagnosticOwnerIdentityRef = currentOwnerIdentityRef
            }
            profileAvatarDiagnosticEvents.add(event)
            if (profileAvatarDiagnosticEvents.size > 100) {
                profileAvatarDiagnosticEvents.removeAt(0)
            }
        }
    }

    suspend fun bindRealtimeSession(identity: RemoteIdentityStatus): String {
        val serverUrl = realtimeServerUrl ?: return ""
        var token = realtimeSessionToken ?: return ""
        val remoteUserId = realtimeRemoteUserId ?: return ""
        val identityRef = identity.identityRef ?: return ""
        val store = requireNotNull(chatStore)
        val identityKey = store.identityKey(identityRef) ?: return ""
        val deviceKey = store.activeDeviceKey(serverUrl, remoteUserId, identityRef) ?: run {
            identityKey.close()
            return ""
        }
        val deviceId = deviceKey.deviceId
        if (deviceId.isNullOrBlank()) {
            identityKey.close()
            deviceKey.close()
            return ""
        }
        try {
            val binding = JChatApi.requestSessionDeviceBinding(serverUrl, token, deviceId)
            check(
                binding.userId == remoteUserId &&
                    binding.identityId == identity.identityId &&
                    binding.identityRef == identityRef &&
                    binding.deviceId == deviceId &&
                    binding.expiresAt > Instant.now().epochSecond
            ) {
                "El servidor devolvió un desafío de sesión inválido."
            }
            val identitySignature = IdentityKeyService.sign(
                identityKey.privateSeed,
                IdentityProtocol.identitySessionBindingMessage(binding)
            )
            val deviceSignature = IdentityKeyService.sign(
                deviceKey.privateSeed,
                IdentityProtocol.deviceSessionBindingMessage(binding)
            )
            token = JChatApi.confirmSessionDeviceBinding(
                serverUrl,
                token,
                binding,
                identitySignature,
                deviceSignature
            )
            realtimeSessionToken = token
            onRealtimeSessionTokenUpdated?.invoke(token)
            return token
        } finally {
            identityKey.close()
            deviceKey.close()
        }
    }

    private suspend fun authorizedWebDevice(deviceId: String): com.example.jchat.data.auth.RemoteIdentityDevice {
        val serverUrl = requireNotNull(realtimeServerUrl) { "El servidor Realtime no está configurado." }
        val token = requireNotNull(realtimeSessionToken) { "La sesión Android ya no está autenticada." }
        val device = JChatApi.identityDevices(serverUrl, token).firstOrNull {
            it.deviceId == deviceId && it.status == "ACTIVE" && it.type == "WEB"
        }
        return requireNotNull(device) {
            "El dispositivo Web no está registrado, activo o vinculado a esta identidad."
        }
    }

    private suspend fun verifyWebHistorySignature(
        deviceId: String,
        canonicalBytes: ByteArray,
        encodedSignature: String
    ) {
        val device = authorizedWebDevice(deviceId)
        val publicKey = Base64.getUrlDecoder().decode(device.signingPublicKey)
        val signature = HistoryTransferProtocol.decode(encodedSignature)
        require(IdentityKeyService.verify(publicKey, canonicalBytes, signature)) {
            "La firma del dispositivo Web no es válida."
        }
    }

    private fun activeHistoryDeviceKey(): StoredDeviceKey {
        val serverUrl = requireNotNull(realtimeServerUrl)
        val remoteUserId = requireNotNull(realtimeRemoteUserId)
        val identityRef = requireNotNull(localIdentityRef)
        val deviceId = requireNotNull(localDeviceId)
        val key = requireNotNull(
            requireNotNull(chatStore).activeDeviceKey(serverUrl, remoteUserId, identityRef)
        ) { "No hay una clave privada activa para este dispositivo Android." }
        if (key.deviceId != deviceId) {
            key.close()
            error("La clave privada no corresponde al dispositivo autenticado.")
        }
        return key
    }

    private fun signHistoryTransfer(canonicalBytes: ByteArray): String {
        val key = activeHistoryDeviceKey()
        return try {
            HistoryTransferProtocol.encode(
                IdentityKeyService.sign(key.privateSeed, canonicalBytes)
            )
        } finally {
            key.close()
        }
    }

    private suspend fun handleHistoryTransferEvent(
        store: SqlCipherChatStore,
        accountId: String,
        event: RealtimeInboundEvent
    ) {
        when (event) {
            is RealtimeInboundEvent.Error -> {
                if (event.code.startsWith("history_transfer_")) {
                    recordHistoryTransferStatus(
                        "Realtime respondió ${event.code}: ${event.message}"
                    )
                }
            }
            is RealtimeInboundEvent.HistoryTransferRequest -> {
                ensureLocalRealtimeIdentity()
                val identityId = requireNotNull(localIdentityId)
                val deviceId = requireNotNull(localDeviceId)
                require(event.senderIdentityId == identityId)
                require(event.recipientIdentityId == identityId && event.recipientDeviceId == deviceId)
                require(event.senderDeviceId != deviceId)
                verifyWebHistorySignature(
                    event.senderDeviceId,
                    HistoryTransferProtocol.requestSigningBytes(
                        event.transferId,
                        event.senderIdentityId,
                        event.senderDeviceId,
                        event.recipientIdentityId,
                        event.recipientDeviceId
                    ),
                    event.signature
                )
                recordHistoryTransferStatus(
                    "Solicitud autenticada desde Web ${event.senderDeviceId}; preparando transferencia ${event.transferId}."
                )
                store.activeHistoryTransfers(accountId)
                    .filter { it.recipientDeviceId != event.senderDeviceId }
                    .forEach { staleTransfer ->
                        store.removeHistoryTransfer(staleTransfer.transferId)
                        clearHistoryTransferRuntimeState(staleTransfer.transferId)
                        recordHistoryTransferStatus(
                            "Transferencia anterior ${staleTransfer.transferId} descartada por ser para el dispositivo Web revocado ${staleTransfer.recipientDeviceId}."
                        )
                    }
                val existing = store.historyTransfer(event.transferId, accountId)
                val transfer = if (existing != null) {
                    require(existing.serverOrigin == realtimeServerUrl?.trimEnd('/'))
                    require(existing.identityId == identityId)
                    require(existing.senderDeviceId == deviceId)
                    require(existing.recipientDeviceId == event.senderDeviceId)
                    existing
                } else {
                    createHistoryTransfer(store, accountId, event, identityId, deviceId)
                }
                sendHistoryTransferOffer(transfer)
                recordHistoryTransferStatus(
                    "Inicio del snapshot ${transfer.snapshotId} enviado a Web ${transfer.recipientDeviceId}; esperando su confirmación para empezar los bloques."
                )
                ensureHistoryTransferRetryLoop()
            }
            is RealtimeInboundEvent.HistoryTransferResume -> {
                val transfer = requireNotNull(store.historyTransfer(event.transferId, accountId))
                require(event.snapshotId == transfer.snapshotId)
                require(event.recipientIdentityId == transfer.identityId)
                require(event.recipientDeviceId == transfer.recipientDeviceId)
                require(event.receivedBlocks.size <= transfer.totalBlocks)
                require(event.receivedBlocks.toSet().size == event.receivedBlocks.size)
                verifyWebHistorySignature(
                    event.recipientDeviceId,
                    HistoryTransferProtocol.resumeSigningBytes(
                        event.transferId,
                        event.snapshotId,
                        event.receivedBlocks,
                        event.recipientIdentityId,
                        event.recipientDeviceId
                    ),
                    event.signature
                )
                store.markHistoryTransferBlocksReceived(event.transferId, event.receivedBlocks)
                store.historyTransferBlocks(event.transferId).forEach { block ->
                    val key = "${event.transferId}:${block.index}"
                    inFlightHistoryBlocks.remove(key)
                    historyBlockAttempts.remove(key)
                }
                recordHistoryTransferStatus(
                    "Web ${transfer.recipientDeviceId} reanudó ${event.transferId} con ${event.receivedBlocks.size}/${transfer.totalBlocks} bloques confirmados."
                )
                readyHistoryTransfers.add(event.transferId)
                sendPendingHistoryTransferBlocks(store, transfer)
            }
            is RealtimeInboundEvent.HistoryTransferAck -> {
                val transfer = requireNotNull(store.historyTransfer(event.transferId, accountId))
                require(event.snapshotId == transfer.snapshotId)
                require(event.recipientIdentityId == transfer.identityId)
                require(event.recipientDeviceId == transfer.recipientDeviceId)
                require(event.blockId == "${transfer.snapshotId}:${event.blockIndex}")
                require(event.operationId == event.blockId)
                verifyWebHistorySignature(
                    event.recipientDeviceId,
                    HistoryTransferProtocol.ackSigningBytes(
                        event.transferId,
                        event.snapshotId,
                        event.blockId,
                        event.blockIndex,
                        event.blockHash,
                        event.recipientIdentityId,
                        event.recipientDeviceId
                    ),
                    event.signature
                )
                require(store.acknowledgeHistoryTransferBlock(
                    event.transferId,
                    event.blockIndex,
                    event.blockHash
                )) { "ACK recibido para un bloque desconocido." }
                val acknowledgedBlocks = store.historyTransferBlocks(event.transferId)
                    .count { it.acknowledged }
                recordHistoryTransferStatus(
                    "Web ${transfer.recipientDeviceId} confirmó el bloque ${event.blockIndex + 1}/${transfer.totalBlocks} de ${event.transferId}; confirmados $acknowledgedBlocks/${transfer.totalBlocks}."
                )
                val key = "${event.transferId}:${event.blockIndex}"
                inFlightHistoryBlocks.remove(key)
                historyBlockAttempts.remove(key)
                sendPendingHistoryTransferBlocks(store, transfer)
            }
            is RealtimeInboundEvent.HistoryTransferCancel -> {
                val transfer = requireNotNull(store.historyTransfer(event.transferId, accountId))
                require(event.senderIdentityId == transfer.identityId)
                require(event.senderDeviceId == transfer.senderDeviceId)
                require(event.recipientIdentityId == transfer.identityId)
                require(event.recipientDeviceId == transfer.recipientDeviceId)
                verifyWebHistorySignature(
                    transfer.recipientDeviceId,
                    HistoryTransferProtocol.cancelSigningBytes(
                        event.transferId,
                        event.reason,
                        event.senderIdentityId,
                        event.senderDeviceId,
                        event.recipientIdentityId,
                        event.recipientDeviceId
                    ),
                    event.signature
                )
                store.removeHistoryTransfer(event.transferId)
                clearHistoryTransferRuntimeState(event.transferId)
                recordHistoryTransferStatus("La transferencia fue cancelada desde Web.")
            }
            is RealtimeInboundEvent.HistoryTransferComplete -> {
                val transfer = requireNotNull(store.historyTransfer(event.transferId, accountId))
                require(event.snapshotId == transfer.snapshotId)
                require(event.snapshotHash == transfer.snapshotHash)
                require(event.recipientIdentityId == transfer.identityId)
                require(event.recipientDeviceId == transfer.recipientDeviceId)
                verifyWebHistorySignature(
                    event.recipientDeviceId,
                    HistoryTransferProtocol.completeSigningBytes(
                        event.transferId,
                        event.snapshotId,
                        event.snapshotHash,
                        event.recipientIdentityId,
                        event.recipientDeviceId
                    ),
                    event.signature
                )
                val blocks = store.historyTransferBlocks(event.transferId)
                require(blocks.size == transfer.totalBlocks && blocks.all { it.acknowledged }) {
                    "Web indicó finalización antes de confirmar todos los bloques."
                }
                store.saveWebHistorySyncCursor(
                    accountId,
                    transfer.serverOrigin,
                    transfer.recipientDeviceId,
                    transfer.snapshotCutoffCursor
                )
                store.removeHistoryTransfer(event.transferId)
                clearHistoryTransferRuntimeState(event.transferId)
                recordHistoryTransferStatus(
                    "Transferencia ${event.transferId} completada: Web ${transfer.recipientDeviceId} confirmó los ${transfer.totalBlocks} bloques y el snapshot ${transfer.snapshotId}."
                )
                startWebHistorySync(
                    accountId,
                    transfer.serverOrigin,
                    transfer.recipientDeviceId
                )
            }
            else -> Unit
        }
    }

    private fun createHistoryTransfer(
        store: SqlCipherChatStore,
        accountId: String,
        request: RealtimeInboundEvent.HistoryTransferRequest,
        identityId: String,
        deviceId: String
    ): LocalHistoryTransfer {
        val snapshotId = UUID.randomUUID().toString()
        recordHistoryTransferStatus(
            "Leyendo conversaciones y mensajes de SQLCipher para Web ${request.senderDeviceId}."
        )
        val snapshot: HistorySnapshot = store.exportHistorySnapshot(
            accountId,
            identityId,
            snapshotId
        )
        recordHistoryTransferStatus(
            "Historial detectado: ${snapshot.conversations.size} conversaciones y ${snapshot.messages.size} mensajes; cursor de corte ${snapshot.snapshotCutoffCursor}."
        )
        val bytes = snapshot.toTransferBytes()
        require(bytes.isNotEmpty() && bytes.size <= HistoryTransferProtocol.MAX_SNAPSHOT_BYTES) {
            "El historial supera el máximo de 256 MiB admitido para un snapshot."
        }
        val chunkCount = ((bytes.size + HistoryTransferProtocol.MAX_BLOCK_BYTES - 1) /
            HistoryTransferProtocol.MAX_BLOCK_BYTES).coerceAtLeast(1)
        require(chunkCount <= HistoryTransferProtocol.MAX_BLOCKS) {
            "El snapshot supera el máximo de bloques permitido."
        }
        recordHistoryTransferStatus(
            "Snapshot serializado: ${bytes.size} bytes en $chunkCount bloques; guardando para reintentos y reanudación."
        )
        val blocks = (0 until chunkCount).map { index ->
            val start = index * HistoryTransferProtocol.MAX_BLOCK_BYTES
            val end = minOf(start + HistoryTransferProtocol.MAX_BLOCK_BYTES, bytes.size)
            val payload = bytes.copyOfRange(start, end)
            LocalHistoryTransferBlock(
                index = index,
                blockHash = HistoryTransferProtocol.sha256(payload),
                payload = payload,
                acknowledged = false
            )
        }
        val transfer = LocalHistoryTransfer(
            transferId = request.transferId,
            localAccountId = accountId,
            serverOrigin = requireNotNull(realtimeServerUrl).trimEnd('/'),
            snapshotId = snapshotId,
            snapshotCutoffCursor = snapshot.snapshotCutoffCursor.toLong(),
            totalBlocks = chunkCount,
            snapshotHash = HistoryTransferProtocol.sha256(bytes),
            identityId = identityId,
            senderDeviceId = deviceId,
            recipientDeviceId = request.senderDeviceId,
            expiresAt = System.currentTimeMillis() + HistoryTransferProtocol.TRANSFER_TTL_MILLIS
        )
        store.persistHistoryTransfer(transfer, blocks)
        recordHistoryTransferStatus(
            "Snapshot ${transfer.snapshotId} guardado localmente con ${blocks.size} bloques para Web ${transfer.recipientDeviceId}."
        )
        bytes.fill(0)
        return transfer
    }

    private fun sendHistoryTransferOffer(transfer: LocalHistoryTransfer) {
        val signature = signHistoryTransfer(
            HistoryTransferProtocol.startSigningBytes(
                transfer.transferId,
                transfer.snapshotId,
                transfer.snapshotCutoffCursor.toString(),
                transfer.totalBlocks,
                transfer.snapshotHash,
                transfer.identityId,
                transfer.senderDeviceId,
                transfer.identityId,
                transfer.recipientDeviceId
            )
        )
        check(
            realtimeClient?.sendHistoryTransferStart(
                transfer.transferId,
                transfer.snapshotId,
                transfer.snapshotCutoffCursor.toString(),
                transfer.totalBlocks,
                transfer.snapshotHash,
                transfer.identityId,
                transfer.recipientDeviceId,
                signature
            ) == true
        ) { "No se pudo enviar el inicio del snapshot a Web." }
    }

    private suspend fun sendPendingHistoryTransferBlocks(
        store: SqlCipherChatStore,
        transfer: LocalHistoryTransfer
    ) {
        if (!readyHistoryTransfers.contains(transfer.transferId)) return
        historyTransferSendMutex.withLock {
            val blocks = store.historyTransferBlocks(transfer.transferId)
            val active = blocks.count { block ->
                !block.acknowledged &&
                    inFlightHistoryBlocks.containsKey("${transfer.transferId}:${block.index}")
            }
            val available = (HISTORY_TRANSFER_WINDOW - active).coerceAtLeast(0)
            blocks.asSequence()
                .filter { block ->
                    !block.acknowledged &&
                        !inFlightHistoryBlocks.containsKey("${transfer.transferId}:${block.index}") &&
                        (historyBlockAttempts["${transfer.transferId}:${block.index}"] ?: 0) <
                        HISTORY_TRANSFER_MAX_ATTEMPTS
                }
                .take(available)
                .forEach { block -> sendHistoryTransferBlock(transfer, block) }
        }
    }

    private fun sendHistoryTransferBlock(
        transfer: LocalHistoryTransfer,
        block: LocalHistoryTransferBlock
    ) {
        val blockId = "${transfer.snapshotId}:${block.index}"
        val payload = HistoryTransferProtocol.encode(block.payload)
        val signature = signHistoryTransfer(
            HistoryTransferProtocol.blockSigningBytes(
                transfer.transferId,
                transfer.snapshotId,
                blockId,
                block.index,
                transfer.totalBlocks,
                block.blockHash
            )
        )
        val sent = realtimeClient?.sendHistoryTransferBlock(
            transfer.transferId,
            transfer.snapshotId,
            blockId,
            blockId,
            block.index,
            transfer.totalBlocks,
            block.blockHash,
            payload,
            signature
        ) == true
        if (sent) {
            val key = "${transfer.transferId}:${block.index}"
            inFlightHistoryBlocks[key] = System.currentTimeMillis()
            val attempt = historyBlockAttempts.merge(key, 1, Int::plus) ?: 1
            recordHistoryTransferStatus(
                "Bloque ${block.index + 1}/${transfer.totalBlocks} de ${transfer.transferId} enviado por Realtime a Web ${transfer.recipientDeviceId} (intento $attempt); esperando ACK firmado después de persistirlo."
            )
        }
    }

    private fun ensureHistoryTransferRetryLoop() {
        if (historyTransferRetryJob?.isActive == true) return
        historyTransferRetryJob = viewModelScope.launch(Dispatchers.IO) {
            while (true) {
                delay(HISTORY_TRANSFER_RETRY_INTERVAL_MILLIS)
                retryHistoryTransferBlocks()
            }
        }
    }

    private suspend fun retryHistoryTransferBlocks() {
        val accountId = activeAccountId ?: return
        val store = chatStore ?: return
        val now = System.currentTimeMillis()
        for (transfer in store.activeHistoryTransfers(accountId)) {
            for (block in store.historyTransferBlocks(transfer.transferId)) {
                val key = "${transfer.transferId}:${block.index}"
                if (block.acknowledged) {
                    inFlightHistoryBlocks.remove(key)
                    historyBlockAttempts.remove(key)
                    continue
                }
                val lastSent = inFlightHistoryBlocks[key] ?: continue
                if (now - lastSent < HISTORY_TRANSFER_RETRY_AFTER_MILLIS) continue
                val attempts = historyBlockAttempts[key] ?: 0
                if (attempts >= HISTORY_TRANSFER_MAX_ATTEMPTS) {
                    inFlightHistoryBlocks.remove(key)
                    continue
                }
                sendHistoryTransferBlock(transfer, block)
            }
            sendPendingHistoryTransferBlocks(store, transfer)
        }
    }

    private suspend fun resumeLocalHistoryTransfers() {
        val accountId = activeAccountId ?: return
        val currentIdentityId = localIdentityId ?: return
        val currentDeviceId = localDeviceId ?: return
        val serverOrigin = realtimeServerUrl?.trimEnd('/') ?: return
        val store = chatStore ?: return
        store.cleanupExpiredHistoryTransfers()
        val transfers = store.activeHistoryTransfers(accountId)
        for (transfer in transfers) {
            if (
                transfer.serverOrigin != serverOrigin ||
                transfer.identityId != currentIdentityId ||
                transfer.senderDeviceId != currentDeviceId
            ) continue
            clearHistoryTransferRuntimeState(transfer.transferId)
            readyHistoryTransfers.remove(transfer.transferId)
            sendHistoryTransferOffer(transfer)
        }
        if (transfers.isNotEmpty()) ensureHistoryTransferRetryLoop()
    }

    private suspend fun resumeWebHistorySyncs() {
        val accountId = activeAccountId ?: return
        val serverOrigin = realtimeServerUrl?.trimEnd('/') ?: return
        val store = chatStore ?: return
        store.cleanupWebHistorySyncOperations()
        val webDevices = store.webHistorySyncDevices(accountId, serverOrigin)
        if (webDevices.isEmpty()) {
            recordHistoryTransferStatus(
                "No hay un navegador Web sincronizado con esta cuenta; importa el historial desde Web para activar la sincronización."
            )
            return
        }
        webDevices.forEach { webDeviceId ->
            startWebHistorySync(accountId, serverOrigin, webDeviceId)
        }
    }

    private fun startWebHistorySync(
        accountId: String,
        serverOrigin: String,
        webDeviceId: String
    ) {
        val key = "$accountId:$serverOrigin:$webDeviceId"
        synchronized(webHistorySyncJobs) {
            if (webHistorySyncJobs[key]?.isActive == true) return
            var retryAfterFailure = false
            val job = viewModelScope.launch(Dispatchers.IO) {
                try {
                    val store = requireNotNull(chatStore)
                    while (activeAccountId == accountId) {
                        val cursor = store.webHistorySyncCursor(accountId, serverOrigin, webDeviceId)
                        val changes = store.historyMessageChangesAfter(accountId, cursor)
                        if (changes.isEmpty()) {
                            delay(HISTORY_SYNC_POLL_INTERVAL_MILLIS)
                            continue
                        }
                        var retryBatch = false
                        for (change in changes) {
                            if (change.cursor <= cursor) continue
                            if (change.action == "DELETE") {
                                store.saveWebHistorySyncCursor(
                                    accountId,
                                    serverOrigin,
                                    webDeviceId,
                                    change.cursor
                                )
                                recordHistoryTransferStatus(
                                    "Web no admite propagar borrados todavía; se omitió el borrado ${change.operationId} y continuará la sincronización."
                                )
                                continue
                            }
                            if (store.isWebHistoryOperationSynced(
                                    accountId,
                                    serverOrigin,
                                    webDeviceId,
                                    change.operationId
                                )
                            ) {
                                store.saveWebHistorySyncCursor(
                                    accountId,
                                    serverOrigin,
                                    webDeviceId,
                                    change.cursor
                                )
                                continue
                            }
                            val message = store.historyMessageForChange(change, accountId)
                            if (message == null) {
                                store.saveWebHistorySyncCursor(
                                    accountId,
                                    serverOrigin,
                                    webDeviceId,
                                    change.cursor
                                )
                                continue
                            }
                            val payload = Base64.getDecoder().decode(message.payloadBase64)
                            val identityId = requireNotNull(localIdentityId)
                            val result = realtimeClient?.sendAndAwaitDurableAcknowledgment(
                                messageId = message.messageId,
                                conversationId = message.conversationId,
                                recipientIdentityId = identityId,
                                recipientDeviceId = webDeviceId,
                                encryptedPayload = Base64.getUrlEncoder().withoutPadding()
                                    .encodeToString(payload),
                                clientCreatedAt = message.clientCreatedAt,
                                senderSequence = message.senderSequence ?: 0L,
                                operationId = message.operationId
                            ) ?: RealtimeSendResult.NotConnected
                            payload.fill(0)
                            if (result !is RealtimeSendResult.Acknowledged
                                || result.status != "delivered"
                            ) {
                                recordHistoryTransferStatus(
                                    "Esperando confirmación Web para ${message.operationId}."
                                )
                                retryBatch = true
                                break
                            }
                            store.markWebHistoryOperationSynced(
                                accountId,
                                serverOrigin,
                                webDeviceId,
                                message.operationId
                            )
                            store.saveWebHistorySyncCursor(
                                accountId,
                                serverOrigin,
                                webDeviceId,
                                change.cursor
                            )
                        }
                        if (retryBatch) delay(HISTORY_SYNC_POLL_INTERVAL_MILLIS)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (exception: Exception) {
                    recordHistoryTransferStatus(
                        exception.message ?: "Falló la sincronización incremental Web."
                    )
                    Log.w(TAG, "Falló la sincronización incremental con Web.", exception)
                    retryAfterFailure = true
                    delay(HISTORY_SYNC_POLL_INTERVAL_MILLIS)
                } finally {
                    webHistorySyncJobs.remove(key)
                    if (retryAfterFailure && activeAccountId == accountId) {
                        startWebHistorySync(accountId, serverOrigin, webDeviceId)
                    }
                }
            }
            webHistorySyncJobs[key] = job
        }
    }

    private fun clearHistoryTransferRuntimeState(transferId: String) {
        val prefix = "$transferId:"
        inFlightHistoryBlocks.keys.removeAll { it.startsWith(prefix) }
        historyBlockAttempts.keys.removeAll { it.startsWith(prefix) }
        readyHistoryTransfers.remove(transferId)
    }

    private fun recordHistoryTransferStatus(message: String) {
        _historyTransferStatus.value = message
        synchronized(historyTransferDiagnosticsLock) {
            val timestampedMessage = "${java.time.Instant.now()} $message"
            val updated = _historyTransferDiagnostics.value + timestampedMessage
            _historyTransferDiagnostics.value = if (updated.size <= 100) {
                updated
            } else {
                updated.take(5) + updated.takeLast(95)
            }
        }
    }

    fun onRealtimeEvent(event: RealtimeInboundEvent) {
        val scope = if (event is RealtimeInboundEvent.CallEvent) {
            callEventScope
        } else {
            viewModelScope
        }
        scope.launch(Dispatchers.IO) {
            var eventStore: SqlCipherChatStore? = null
            var eventAccountId: String? = null
            try {
                val store = requireNotNull(chatStore)
                val accountId = activeAccountId ?: return@launch
                eventStore = store
                eventAccountId = accountId
                if (
                    event is RealtimeInboundEvent.HistoryTransferRequest ||
                    event is RealtimeInboundEvent.HistoryTransferAck ||
                    event is RealtimeInboundEvent.HistoryTransferResume ||
                    event is RealtimeInboundEvent.HistoryTransferCancel ||
                    event is RealtimeInboundEvent.HistoryTransferComplete
                ) {
                    handleHistoryTransferEvent(store, accountId, event)
                    return@launch
                }
                if (
                    event is RealtimeInboundEvent.RecipientOnline ||
                    event is RealtimeInboundEvent.FileTransferOffer ||
                    event is RealtimeInboundEvent.FileTransferAccept ||
                    event is RealtimeInboundEvent.FileChunkAck ||
                    event is RealtimeInboundEvent.FileTransferComplete ||
                    event is RealtimeInboundEvent.FileTransferStatus ||
                    event is RealtimeInboundEvent.FileTransferCancelled ||
                    event is RealtimeInboundEvent.FileTransferError ||
                    event is RealtimeInboundEvent.BinaryFrame
                ) {
                    handleFileTransferEvent(store, accountId, event)
                }
                when (event) {
                    is RealtimeInboundEvent.Error -> {
                        if (event.code.startsWith("call_")) {
                            _callErrors.tryEmit(event)
                        }
                        if (event.code.startsWith("profile_")) {
                            recordProfileAvatarDiagnostic(
                                "error_realtime",
                                event.code,
                                event.message
                            )
                        }
                        if (event.code.contains("message_deletion")) {
                            val latest = _messageDeletionDiagnostics.value.firstOrNull()
                            if (latest != null && latest.status != "CONFIRMED") {
                                pendingMessageDeletions.remove(latest.messageId)
                                earlyMessageDeletionConfirmations.remove(latest.messageId)
                                updateMessageDeletionDiagnostic(
                                    latest.messageId,
                                    latest.peerIdentityId,
                                    "FAILED",
                                    event.message
                                )
                            }
                            if (latest?.status != "CONFIRMED") {
                                _messageDeletionError.value = event.message
                            }
                        } else if (event.code.startsWith("history_transfer_")) {
                            recordHistoryTransferStatus(
                                "Realtime respondió ${event.code}: ${event.message}"
                            )
                        } else {
                            val pendingTransfer = _fileTransfers.value.firstOrNull {
                                it.direction == "SEND" &&
                                    it.state in setOf(
                                        "PENDING", "OFFERED", "SENDING", "WAITING_COMPLETION"
                                    )
                            }
                            if (
                                pendingTransfer != null &&
                                event.code in setOf("forbidden", "invalid_binary_frame")
                            ) {
                                updateFileTransfer(
                                    pendingTransfer,
                                    "ERROR",
                                    "Realtime devolvió ${event.code}: ${event.message}"
                                )
                                _messageSendError.value = event.message
                            } else {
                                Log.w(
                                    TAG,
                                    "Realtime devolvió un error: ${event.code}: ${event.message}"
                                )
                            }
                        }

                    }
                    is RealtimeInboundEvent.CallEvent -> {
                        handleCallSignal(store, accountId, event.signal)
                    }
                    is RealtimeInboundEvent.Delivery -> {
                    val senderIsLocal = event.senderIdentityId == localIdentityId
                        val senderIdentityRef =
                            if (senderIsLocal) "local" else event.senderIdentityId
                    val accountConversations = store.conversations(accountId)
                    var conversation = event.conversationId?.let { conversationId ->
                        accountConversations.firstOrNull { it.id == conversationId }
                    }
                    if (conversation == null && !senderIsLocal) {
                        conversation =
                            store.conversationForPeerIdentity(accountId, event.senderIdentityId)
                    }
                    if (conversation == null && !senderIsLocal) {
                        synchronizeRealtimeRoutes()
                        conversation =
                            store.conversationForPeerIdentity(accountId, event.senderIdentityId)
                    }
                    if (conversation == null) {
                        Log.w(
                            TAG,
                            if (senderIsLocal) {
                                "MESSAGE_DROPPED_SELF_SYNC_UNKNOWN_CONVERSATION " +
                                    "conversation_id=${event.conversationId}"
                            } else {
                                "MESSAGE_DROPPED_UNKNOWN_SENDER identity_id=${event.senderIdentityId}"
                            }
                        )
                        return@launch
                    }
                    if (store.isMessageMarkedDeleted(event.messageId)) {
                        realtimeClient?.acknowledge(
                            event.messageId,
                            event.senderIdentityId,
                            event.senderDeviceId,
                            event.operationId
                        )
                        refreshActiveConversation(store, accountId)
                        return@launch
                    }
                    val payload = try {
                        Base64.getUrlDecoder().decode(event.encryptedPayload)
                    } catch (_: Exception) {
                        return@launch
                    }
                    val sticker = try {
                        ChatMessagePayload.decodeSticker(payload)
                    } catch (exception: IllegalArgumentException) {
                        Log.w(TAG, "Se rechazó un sticker Realtime no válido.", exception)
                        return@launch
                    }
                    val gif = try {
                        ChatMessagePayload.decodeGif(payload)?.also {
                            GifImageProcessor.validateGifBytes(it.bytes, it.width, it.height)
                        }
                    } catch (exception: IOException) {
                        Log.w(
                            TAG,
                            "Se rechazó un GIF Realtime que Android no pudo decodificar.",
                            exception
                        )
                        return@launch
                    } catch (exception: IllegalArgumentException) {
                        Log.w(TAG, "Se rechazó un GIF Realtime no válido.", exception)
                        return@launch
                    }
                    if (ChatMessagePayload.isSticker(payload) && sticker == null) {
                        Log.w(TAG, "Se rechazó un sticker Realtime incompleto.")
                        return@launch
                    }
                    if (ChatMessagePayload.isGif(payload) && gif == null) {
                        Log.w(TAG, "Se rechazó un GIF Realtime incompleto.")
                        return@launch
                    }
                    if (ChatMessagePayload.isStickerReference(payload)) {
                        Log.w(TAG, "Se rechazó una referencia local de sticker recibida por Realtime.")
                        return@launch
                    }
                    if (ChatMessagePayload.isGifReference(payload)) {
                        Log.w(TAG, "Se rechazó una referencia local de GIF recibida por Realtime.")
                        return@launch
                    }
                    var messageInserted = false
                    if (sticker == null && gif == null) {
                        messageInserted = store.saveMessage(
                            messageId = event.messageId,
                            operationId = event.operationId,
                            conversationId = conversation.id,
                            senderIdentityRef = senderIdentityRef,
                            senderDeviceId = event.senderDeviceId,
                            createdAt = event.clientCreatedAt ?: System.currentTimeMillis(),
                            plaintext = ChatMessagePayload.displayText(payload),
                            encryptedEnvelope = payload,
                            deliveryState = "DELIVERED",
                            isMine = senderIsLocal,
                            clientCreatedAt = event.clientCreatedAt ?: System.currentTimeMillis(),
                            senderSequence = event.senderSequence,
                            acceptedAt = event.acceptedAt,
                            deliveredAt = System.currentTimeMillis()
                        )
                    } else if (sticker != null) {
                        StickerImageProcessor.validateReceivedSticker(sticker)
                        val fileManager = requireNotNull(mediaFileManager) {
                            "El almacenamiento local de stickers no está disponible."
                        }
                        val serverOrigin = store.conversationServerOrigin(
                            conversation.id,
                            accountId
                        )
                        val filePath = fileManager.saveReceivedSticker(
                            serverOrigin,
                            accountId,
                            sticker.format,
                            sticker.bytes
                        )
                        var keepFile = false
                        try {
                            val stored = store.saveMessage(
                                messageId = event.messageId,
                                operationId = event.operationId,
                                conversationId = conversation.id,
                                senderIdentityRef = senderIdentityRef,
                                senderDeviceId = event.senderDeviceId,
                                createdAt = event.clientCreatedAt ?: System.currentTimeMillis(),
                                plaintext = ChatMessagePayload.STICKER_PLACEHOLDER,
                                encryptedEnvelope = ChatMessagePayload.stickerReference(
                                    UUID.randomUUID().toString()
                                ),
                                deliveryState = "DELIVERED",
                                isMine = senderIsLocal,
                                clientCreatedAt = event.clientCreatedAt ?: System.currentTimeMillis(),
                                senderSequence = event.senderSequence,
                                acceptedAt = event.acceptedAt,
                                deliveredAt = System.currentTimeMillis(),
                                stickerAttachment = StoredMessageSticker(
                                    messageId = event.messageId,
                                    serverOrigin = serverOrigin,
                                    localAccountId = accountId,
                                    filePath = filePath,
                                    format = sticker.format,
                                    width = sticker.width,
                                    height = sticker.height,
                                    sha256 = sticker.sha256,
                                    sizeBytes = sticker.bytes.size.toLong()
                                )
                            )
                            messageInserted = stored
                            keepFile = stored
                        } finally {
                            if (!keepFile) {
                                fileManager.deleteSticker(
                                    serverOrigin,
                                    accountId,
                                    filePath
                                )
                            }
                        }
                    } else {
                        val receivedGif = requireNotNull(gif)
                        val fileManager = requireNotNull(mediaFileManager) {
                            "El almacenamiento local de GIFs no está disponible."
                        }
                        val serverOrigin = store.conversationServerOrigin(
                            conversation.id,
                            accountId
                        )
                        val filePath = fileManager.saveReceivedGif(
                            serverOrigin,
                            accountId,
                            receivedGif.bytes
                        )
                        var keepFile = false
                        try {
                            val stored = store.saveMessage(
                                messageId = event.messageId,
                                operationId = event.operationId,
                                conversationId = conversation.id,
                                senderIdentityRef = senderIdentityRef,
                                senderDeviceId = event.senderDeviceId,
                                createdAt = event.clientCreatedAt ?: System.currentTimeMillis(),
                                plaintext = ChatMessagePayload.GIF_PLACEHOLDER,
                                encryptedEnvelope = ChatMessagePayload.gifReference(
                                    UUID.randomUUID().toString()
                                ),
                                deliveryState = "DELIVERED",
                                isMine = senderIsLocal,
                                clientCreatedAt = event.clientCreatedAt ?: System.currentTimeMillis(),
                                senderSequence = event.senderSequence,
                                acceptedAt = event.acceptedAt,
                                deliveredAt = System.currentTimeMillis(),
                                gifAttachment = StoredMessageGif(
                                    messageId = event.messageId,
                                    serverOrigin = serverOrigin,
                                    localAccountId = accountId,
                                    filePath = filePath,
                                    width = receivedGif.width,
                                    height = receivedGif.height,
                                    sha256 = receivedGif.sha256,
                                    sizeBytes = receivedGif.bytes.size.toLong()
                                )
                            )
                            messageInserted = stored
                            keepFile = stored
                        } finally {
                            if (!keepFile) {
                                fileManager.deleteGif(serverOrigin, accountId, filePath)
                            }
                        }
                    }
                    realtimeClient?.acknowledge(
                        event.messageId,
                        event.senderIdentityId,
                        event.senderDeviceId,
                        event.operationId
                    )
                    val notificationContext = appContext
                    if (notificationContext != null && !senderIsLocal) {
                        NotificationDiagnosticStore.record(
                            notificationContext,
                            "REALTIME_MESSAGE",
                            if (messageInserted) "STORED" else "DUPLICATE",
                            if (messageInserted) {
                                "El mensaje entrante se guardó desde Realtime."
                            } else {
                                "El mensaje ya existía localmente; se revisará su aviso pendiente."
                            }
                        )
                        val serverOrigin = store.conversationServerOrigin(
                            conversation.id,
                            accountId
                        )
                        ChatNotificationPublisher.showRecovered(
                            notificationContext,
                            store,
                            serverOrigin,
                            accountId,
                            conversation.id
                        )
                    } else if (notificationContext == null) {
                        Log.e(TAG, "No hay contexto de aplicación para publicar el aviso Realtime.")
                    }
                    Log.i(TAG, "MESSAGE_RECEIVED_BY_RECIPIENT message_id=${event.messageId}")
                    refreshActiveConversation(store, accountId)
                    }
                    is RealtimeInboundEvent.Acknowledgment -> {
                    val deliveryState = when (event.status) {
                        "accepted_forwarded", "accepted_queued", "duplicate_accepted" -> "SENT"
                        "delivered" -> "DELIVERED"
                        "recipient_offline" -> "PENDING"
                        "rejected_invalid", "rejected_unauthorized",
                        "rejected_expired", "rejected_capacity" -> "FAILED"
                        else -> "PENDING"
                    }
                    store.updateDeliveryState(
                        event.messageId,
                        deliveryState,
                        acceptedAt = event.acceptedAt
                    )
                    Log.i(TAG, "MESSAGE_ACKNOWLEDGED message_id=${event.messageId} status=${event.status}")
                    refreshActiveConversation(store, accountId)
                    }
                    is RealtimeInboundEvent.Read -> {
                    store.markMessageRead(event.messageId)
                    Log.i(TAG, "MESSAGE_READ message_id=${event.messageId}")
                    refreshActiveConversation(store, accountId)
                    }
                    is RealtimeInboundEvent.MessageDeleted -> {
                        handleMessageDeletedEvent(store, accountId, event)
                    }
                    is RealtimeInboundEvent.MessageDeletionAcknowledgment -> {
                        when (event.status) {
                            "sent" -> updateMessageDeletionDiagnostic(
                                event.messageId,
                                _messageDeletionDiagnostics.value
                                    .firstOrNull { it.messageId == event.messageId }
                                    ?.peerIdentityId,
                                "RELAYED",
                                "Realtime entregó la solicitud; todavía falta la confirmación del otro dispositivo."
                            )
                            "recipient_offline" -> {
                                val peerIdentityId = _messageDeletionDiagnostics.value
                                    .firstOrNull { it.messageId == event.messageId }
                                    ?.peerIdentityId
                                val wasConfirmed = _messageDeletionDiagnostics.value
                                    .any {
                                        it.messageId == event.messageId &&
                                            it.status == "CONFIRMED"
                                    }
                                if (!wasConfirmed) {
                                    pendingMessageDeletions.remove(event.messageId)
                                    earlyMessageDeletionConfirmations.remove(event.messageId)
                                }
                                updateMessageDeletionDiagnostic(
                                    event.messageId,
                                    peerIdentityId,
                                    "OFFLINE",
                                    "El otro dispositivo no está conectado. El servidor no guarda ni reintenta este evento."
                                )
                                if (!wasConfirmed) {
                                    _messageDeletionError.value =
                                        "La otra persona no está conectada. El borrado no se guardó ni se reintentará."
                                }
                            }
                            else -> updateMessageDeletionDiagnostic(
                                event.messageId,
                                _messageDeletionDiagnostics.value
                                    .firstOrNull { it.messageId == event.messageId }
                                    ?.peerIdentityId,
                                "FAILED",
                                "Realtime no pudo entregar la solicitud: ${event.status}."
                            )
                        }
                    }
                    is RealtimeInboundEvent.MessageDeletionConfirmation ->
                        handleMessageDeletionConfirmation(store, accountId, event)
                    is RealtimeInboundEvent.RecipientOnline -> {
                        Log.i(
                            TAG,
                            "RECIPIENT_ONLINE recipient_identity_id=${event.recipientIdentityId} " +
                                "recipient_device_id=${event.recipientDeviceId}"
                        )
                        flushPendingMessages()
                    }
                    is RealtimeInboundEvent.ProfileAvatarPolicyUpdate -> {
                        receiveProfileAvatarPolicy(event)
                    }
                    is RealtimeInboundEvent.ProfileNameUpdated -> {
                        receiveProfileNameUpdate(event)
                    }
                    is RealtimeInboundEvent.ContactNamesSyncRequest -> {
                        if (event.requesterIdentityId == localIdentityId) {
                            val sent = publishLocalContactNamesSnapshot(event.requestId)
                            if (!sent) {
                                Log.w(TAG, "No se pudo responder a la sincronización de nombres de contactos.")
                            }
                        }
                    }
                    is RealtimeInboundEvent.ContactNamesSyncState -> {
                        applyContactNamesSnapshot(event)
                    }
                    is RealtimeInboundEvent.ProfileAvatarPolicyResult -> {
                        recordProfileAvatarDiagnostic(
                            "respuesta_politica",
                            event.status,
                            "El servidor respondió al cambio de permisos."
                        )
                    }
                    is RealtimeInboundEvent.ProfileAvatarUpdated -> {
                        receiveProfileAvatarState(
                            event.ownerIdentityId,
                            event.ownerUserId,
                            event.manifest,
                            event.signature,
                            event.policy,
                            event.policySignature,
                            requestImageIfMissing = true
                        )
                    }
                    is RealtimeInboundEvent.ProfileAvatarSyncRequest -> {
                        val contact = chatStore
                            ?.profileAvatarContacts(localIdentityRef.orEmpty())
                            ?.firstOrNull { it.identityRef == event.requesterIdentityRef }
                        val recipientDetails =
                            "contact=${contact?.displayName ?: "desconocido"} " +
                                "identity=...${event.requesterIdentityRef.takeLast(8)} " +
                                "device=...${event.requesterDeviceId.takeLast(8)}"
                        pendingProfileAvatarRequests[event.requestId] = recipientDetails
                        recordProfileAvatarDiagnostic(
                            "solicitud_dispositivo",
                            "recibida",
                            "$recipientDetails request_id=${event.requestId}"
                        )
                        respondToProfileAvatarSync(event)
                    }
                    is RealtimeInboundEvent.ProfileAvatarSyncStatus -> {
                        Log.i(
                            TAG,
                            "PROFILE_AVATAR_SYNC_STATUS request_id=${event.requestId} " +
                                "status=${event.status}"
                        )
                    }
                    is RealtimeInboundEvent.ProfileAvatarResult -> {
                        val recipient = pendingProfileAvatarRequests.remove(event.requestId)
                        recordProfileAvatarDiagnostic(
                            "resultado_realtime",
                            event.status,
                            "${recipient ?: "request_id=${event.requestId}"} " +
                                "request_id=${event.requestId}"
                        )
                    }
                    is RealtimeInboundEvent.ProfileAvatarState -> {
                        receiveProfileAvatarState(
                            event.ownerIdentityId,
                            event.ownerUserId,
                            event.manifest,
                            event.signature,
                            event.policy,
                            event.policySignature,
                            imageBytes = event.imageBytes
                        )
                    }
                    is RealtimeInboundEvent.ProfileNameUpdateResult -> {
                        Log.i(
                            TAG,
                            "PROFILE_NAME_UPDATE_RESULT status=${event.status} " +
                                "queued_recipients=${event.queuedRecipients}"
                        )
                    }
                    else -> Unit
                }
            } catch (exception: Exception) {
                val transferId = when (event) {
                    is RealtimeInboundEvent.HistoryTransferRequest -> event.transferId
                    is RealtimeInboundEvent.HistoryTransferAck -> event.transferId
                    is RealtimeInboundEvent.HistoryTransferResume -> event.transferId
                    is RealtimeInboundEvent.HistoryTransferCancel -> event.transferId
                    is RealtimeInboundEvent.HistoryTransferComplete -> event.transferId
                    is RealtimeInboundEvent.FileTransferOffer -> event.transferId
                    is RealtimeInboundEvent.FileTransferAccept -> event.transferId
                    is RealtimeInboundEvent.FileChunkAck -> event.transferId
                    is RealtimeInboundEvent.FileTransferComplete -> event.transferId
                    is RealtimeInboundEvent.FileTransferStatus -> event.transferId
                    is RealtimeInboundEvent.FileTransferCancelled -> event.transferId
                    is RealtimeInboundEvent.FileTransferError -> event.transferId
                    is RealtimeInboundEvent.BinaryFrame ->
                        FileTransferProtocol.transferIdOrNull(event.bytes)
                    else -> null
                }
                if (
                    event is RealtimeInboundEvent.HistoryTransferRequest ||
                    event is RealtimeInboundEvent.HistoryTransferAck ||
                    event is RealtimeInboundEvent.HistoryTransferResume ||
                    event is RealtimeInboundEvent.HistoryTransferCancel ||
                    event is RealtimeInboundEvent.HistoryTransferComplete
                ) {
                    recordHistoryTransferStatus(
                        exception.message ?: "No se pudo procesar la transferencia de historial."
                    )
                }
                transferId?.let { id ->
                    val transfer = eventStore?.let { store ->
                        eventAccountId?.let { accountId ->
                            findCurrentTransfer(store, accountId, id)
                        }
                    }
                    recordFileTransferDiagnostic(
                        transfer = transfer,
                        transferId = id,
                        stage = "REALTIME_EVENT_FAILED",
                        detail = "Falló el procesamiento de un evento Realtime.",
                        state = transfer?.state ?: "ERROR",
                        exception = exception
                    )
                }
                Log.w(TAG, "No se pudo procesar un evento Realtime.", exception)
            }
        }
    }

    fun retainCallSession() {
        callSessionRetained = true
    }

    fun releaseCallSession() {
        callSessionRetained = false
        if (viewModelWasCleared) callEventScope.cancel()
    }

    override fun onCleared() {
        viewModelWasCleared = true
        if (!callSessionRetained) callEventScope.cancel()
        super.onCleared()
    }

    fun markVisibleMessagesRead(
        context: Context,
        serverOrigin: String,
        conversationId: String
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val store = requireNotNull(chatStore)
            val accountId = activeAccountId ?: return@launch
            val messages = store.messages(conversationId, accountId)
            messages.filter { !it.isMine && it.readAt == null }.forEach { message ->
                store.markMessageRead(message.id)
                val deviceId = message.senderDeviceId
                if (deviceId != null) {
                    realtimeClient?.markRead(message.id, message.senderIdentityRef, deviceId)
                    Log.i(TAG, "MESSAGE_READ_SENT message_id=${message.id}")
                }
            }
            ChatNotificationPublisher.refreshConversation(
                context.applicationContext,
                store,
                serverOrigin,
                accountId,
                conversationId
            )
            refreshActiveConversation(store, accountId)
        }
    }

    fun flushPendingMessages() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val client = realtimeClient ?: return@launch
                val store = requireNotNull(chatStore)
                val accountId = activeAccountId ?: return@launch
                store.pendingPackets().forEach { packet ->
                    val conversation = store.conversations(accountId)
                        .firstOrNull { it.id == packet.conversationId }
                        ?: return@forEach
                    val route = ensureRealtimeRoute(store, conversation, accountId)
                        ?: return@forEach
                    val payload = try {
                        when {
                            ChatMessagePayload.isStickerReference(packet.encryptedEnvelope) -> {
                                val attachment = store.messageSticker(packet.messageId, accountId)
                                    ?: error("No existe el archivo local del sticker pendiente.")
                                require(
                                    attachment.serverOrigin.trimEnd('/') ==
                                        packet.routeServerOrigin.trimEnd('/') &&
                                        attachment.localAccountId == accountId
                                ) { "El sticker pendiente pertenece a otra cuenta o servidor." }
                                val bytes = requireNotNull(mediaFileManager) {
                                    "El almacenamiento local de stickers no está disponible."
                                }.readSticker(
                                    attachment.serverOrigin,
                                    accountId,
                                    attachment.filePath
                                )
                                require(ChatMessagePayload.sha256(bytes) == attachment.sha256) {
                                    "El hash del sticker pendiente no coincide."
                                }
                                ChatMessagePayload.encodeSticker(
                                    bytes,
                                    attachment.format,
                                    attachment.width,
                                    attachment.height
                                )
                            }
                            ChatMessagePayload.isGifReference(packet.encryptedEnvelope) -> {
                                val attachment = store.messageGif(packet.messageId, accountId)
                                    ?: error("No existe el archivo GIF local pendiente.")
                                require(
                                    attachment.serverOrigin.trimEnd('/') ==
                                        packet.routeServerOrigin.trimEnd('/') &&
                                        attachment.localAccountId == accountId
                                ) { "El GIF pendiente pertenece a otra cuenta o servidor." }
                                val bytes = requireNotNull(mediaFileManager) {
                                    "El almacenamiento local de GIFs no está disponible."
                                }.readGif(
                                    attachment.serverOrigin,
                                    accountId,
                                    attachment.filePath
                                )
                                require(bytes.size.toLong() == attachment.sizeBytes) {
                                    "El tamaño del GIF pendiente no coincide."
                                }
                                require(ChatMessagePayload.sha256(bytes) == attachment.sha256) {
                                    "El hash del GIF pendiente no coincide."
                                }
                                ChatMessagePayload.encodeGif(bytes)
                            }
                            else -> packet.encryptedEnvelope
                        }
                    } catch (exception: CancellationException) {
                        throw exception
                    } catch (exception: Exception) {
                        Log.e(
                            TAG,
                            "No se pudo reconstruir el adjunto multimedia pendiente " +
                                "message_id=${packet.messageId}",
                            exception
                        )
                        _messageSendError.value =
                            exception.message
                                ?: "No se pudo reconstruir el adjunto multimedia pendiente."
                        store.updateDeliveryState(
                            packet.messageId,
                            "PENDING",
                            "El archivo multimedia local no está disponible; el mensaje queda pendiente."
                        )
                        return@forEach
                    }
                    val result = client.sendAndAwaitAcknowledgment(
                        packet.messageId,
                        conversation.id,
                        route.identityId,
                        route.deviceId,
                        Base64.getUrlEncoder().withoutPadding()
                            .encodeToString(payload),
                        packet.createdAt,
                        packet.senderSequence ?: 0L,
                        packet.operationId
                    )
                    when (result) {
                        is RealtimeSendResult.Acknowledged -> {
                            if (
                                result.status == "accepted_forwarded" ||
                                result.status == "accepted_queued" ||
                                result.status == "duplicate_accepted"
                            ) {
                                store.markAccepted(
                                    packet.messageId,
                                    result.acceptedAt ?: packet.createdAt,
                                    "gateway_status=${result.status}"
                                )
                            } else if (result.status == "recipient_offline") {
                                store.updateDeliveryState(
                                    packet.messageId,
                                    "PENDING",
                                    "gateway_status=${result.status}"
                                )
                            }
                        }
                        else -> Unit
                    }
                }
            } catch (exception: Exception) {
                Log.w(TAG, "No se pudieron reenviar los mensajes pendientes.", exception)
            }
        }
    }

    private suspend fun ensureRealtimeRoute(
        store: SqlCipherChatStore,
        conversation: LocalConversation,
        accountId: String
    ): com.example.jchat.data.auth.RealtimeRoute? {
        val serverUrl = realtimeServerUrl ?: return null
        val token = realtimeSessionToken ?: return null
        val remoteUserId = conversation.remoteUserId ?: return null
        val route = JChatApi.realtimeRoute(serverUrl, token, remoteUserId)
        store.saveConversation(
            conversationId = conversation.id,
            routeServerOrigin = serverUrl,
            kind = if (conversation.group) "GROUP" else "DIRECT",
            title = conversation.title,
            remoteUserId = remoteUserId,
            peerIdentityId = route.identityId,
            peerDeviceId = route.deviceId,
            persistenceMode = conversation.persistenceMode,
            localAccountId = accountId
        )
        val ownerIdentityRef = localIdentityRef
        if (!conversation.group && !ownerIdentityRef.isNullOrBlank()) {
            val savedTitle = conversation.title.trim()
            val displayName = if (
                savedTitle.isBlank() ||
                savedTitle.equals("null null", ignoreCase = true)
            ) {
                "Contacto #$remoteUserId"
            } else {
                savedTitle
            }
            store.saveContact(
                identityRef = route.identityRef,
                serverOrigin = serverUrl,
                remoteUserId = remoteUserId,
                email = "",
                displayName = displayName
            )
            store.saveProfileAvatarContact(
                ownerIdentityRef = ownerIdentityRef,
                contactIdentityRef = route.identityRef,
                serverOrigin = serverUrl,
                remoteUserId = remoteUserId,
                displayName = displayName
            )
        }
        return route
    }

    private suspend fun ensureRealtimeRouteForUser(
        serverUrl: String,
        remoteUserId: String
    ): com.example.jchat.data.auth.RealtimeRoute? {
        val token = realtimeSessionToken ?: return null
        return JChatApi.realtimeRoute(serverUrl, token, remoteUserId)
    }

    private suspend fun synchronizeRealtimeRoutes() {
        val accountId = activeAccountId ?: return
        val store = requireNotNull(chatStore)
        store.conversations(accountId)
            .filter { !it.remoteUserId.isNullOrBlank() }
            .forEach { conversation ->
                try {
                    ensureRealtimeRoute(store, conversation, accountId)
                } catch (exception: Exception) {
                    Log.w(
                        TAG,
                        "No se pudo sincronizar la ruta Realtime de la conversación.",
                        exception
                    )
                }

            }
    }

    private suspend fun refreshRealtimeMessagePolicy() {
        val serverUrl = realtimeServerUrl ?: return
        val token = realtimeSessionToken ?: return
        try {
            _realtimeMessagePolicy.value =
                JChatApi.realtimeMessagePolicy(serverUrl, token)
        } catch (exception: Exception) {
            _realtimeMessagePolicy.value = null
            Log.w(TAG, "No se pudo consultar la política de persistencia.", exception)
        }
    }

    private suspend fun ensureLocalRealtimeIdentity() {
        if (localIdentityId.isNullOrBlank() ||
            localDeviceId.isNullOrBlank() ||
            localIdentityRef.isNullOrBlank()
        ) {
            val serverUrl = realtimeServerUrl ?: return
            val token = realtimeSessionToken ?: return
            val identity = JChatApi.currentIdentity(serverUrl, token)
            localIdentityId = identity.identityId
            localDeviceId = identity.sessionDeviceId
            localIdentityRef = identity.identityRef
        }
        val serverUrl = realtimeServerUrl ?: return
        val remoteUserId = realtimeRemoteUserId ?: return
        val identityRef = localIdentityRef ?: return
        chatStore?.let { store ->
            withContext(Dispatchers.IO) {
                store.setAccountIdentityRef(serverUrl, remoteUserId, identityRef)
            }
        }
    }

    private suspend fun publishCurrentProfileMetadata(): Boolean {
        val signer = localProfileSigner() ?: return false
        val (identityRef, deviceKey) = signer
        try {
            val policySent = publishLocalProfilePolicy(identityRef, deviceKey)
            val store = requireNotNull(chatStore)
            var storedManifest = store.profileAvatarMetadata(identityRef, PROFILE_MANIFEST)
            if (storedManifest == null) {
                val accountId = activeAccountId ?: return false
                val serverUrl = realtimeServerUrl ?: return false
                val remoteUserId = realtimeRemoteUserId ?: return false
                val localImage = localProfilePhotoStore?.metadata(serverUrl, remoteUserId)
                updateLocalProfileManifest(
                    localImage,
                    isInitialLoad = false
                )
                storedManifest = store.profileAvatarMetadata(identityRef, PROFILE_MANIFEST)
            }
            val manifestSent = storedManifest?.let {
                publishManifestWithCurrentSigner(it, identityRef, deviceKey)
            } ?: true
            return policySent && manifestSent
        } finally {
            deviceKey.close()
        }
    }

    private suspend fun publishLocalProfilePolicy(): Boolean {
        val signer = localProfileSigner() ?: return false
        val (identityRef, deviceKey) = signer
        try {
            return publishLocalProfilePolicy(identityRef, deviceKey)
        } finally {
            deviceKey.close()
        }
    }

    private suspend fun publishLocalProfilePolicy(
        identityRef: String,
        deviceKey: StoredDeviceKey
    ): Boolean {
        val store = chatStore ?: return false
        val accountId = activeAccountId ?: return false
        val previous = store.profileAvatarMetadata(identityRef, PROFILE_POLICY)
        val previousPolicy = previous?.let {
            ProfileAvatarProtocol.parsePolicy(JSONObject(it.payloadJson))
        }
        val sharingEnabled = store.profileAvatarSharingEnabled(accountId, identityRef)
        val selectedRecipients = store.profileAvatarAllowedRecipients(identityRef)
        val recipients = if (sharingEnabled) selectedRecipients else emptyList()
        val changed = previousPolicy == null ||
            previousPolicy.recipientIdentityRefs != recipients ||
            previousPolicy.privacyMode != ProfileAvatarProtocol.TLS_ONLY
        val policy = ProfileAvatarPolicy(
            ownerIdentityRef = identityRef,
            policyVersion = when {
                previousPolicy == null -> 1
                changed -> previousPolicy.policyVersion + 1
                else -> previousPolicy.policyVersion
            },
            previousPolicyHash = when {
                previousPolicy == null -> ""
                changed -> previousPolicy.hash()
                else -> previousPolicy.previousPolicyHash
            },
            privacyMode = ProfileAvatarProtocol.TLS_ONLY,
            recipientIdentityRefs = recipients,
            signingDeviceId = requireNotNull(deviceKey.deviceId),
            signingKeyId = deviceKey.keyId
        )
        check(ProfileAvatarProtocol.validate(policy)) {
            "La política local de metadatos de perfil no es válida."
        }
        val signature = ProfileAvatarProtocol.sign(policy, deviceKey.privateSeed)
        val encodedSignature = encodeProfileSignature(signature)
        store.saveProfileAvatarMetadata(
            StoredProfileAvatarMetadata(
                identityRef = identityRef,
                stateType = PROFILE_POLICY,
                version = policy.policyVersion,
                stateHash = policy.hash(),
                payloadJson = ProfileAvatarProtocol.policyJson(policy).toString(),
                signature = encodedSignature
            )
        )
        val policySent = realtimeClient?.publishProfileAvatarPolicy(policy, signature) == true
        recordProfileAvatarDiagnostic(
            "actualizacion_permisos",
            if (policySent) "enviada" else "pendiente",
            "sharing_enabled=$sharingEnabled selected=${selectedRecipients.size} " +
                "recipients=${policy.recipientIdentityRefs.size} " +
                "policy_version=${policy.policyVersion}"
        )
        if (!policySent) {
            Log.d(TAG, "La política de perfil quedó guardada para el próximo WebSocket.")
        }
        return policySent
    }

    private suspend fun updateLocalProfileManifest(
        image: LocalProfileImageMetadata?,
        isInitialLoad: Boolean
    ) {
        val signer = localProfileSigner() ?: return
        val (identityRef, deviceKey) = signer
        try {
            val store = requireNotNull(chatStore)
            val existing = store.profileAvatarMetadata(identityRef, PROFILE_MANIFEST)
            val previousManifest = existing?.let {
                ProfileAvatarProtocol.parseManifest(JSONObject(it.payloadJson))
            }
            if (isInitialLoad && previousManifest != null) return
            if (isInitialLoad && image == null) return
            if (image == null &&
                (previousManifest == null || previousManifest.status == "REMOVED")
            ) return
            if (image != null &&
                previousManifest?.status == "AVAILABLE" &&
                previousManifest.imageSha256 == image.sha256 &&
                previousManifest.imageSizeBytes == image.sizeBytes
            ) return

            val manifest = ProfileAvatarManifest(
                identityRef = identityRef,
                avatarVersion = (previousManifest?.avatarVersion ?: 0) + 1,
                updateId = UUID.randomUUID().toString(),
                previousManifestHash = previousManifest?.hash().orEmpty(),
                status = if (image == null) "REMOVED" else "AVAILABLE",
                imageSha256 = image?.sha256.orEmpty(),
                imageSizeBytes = image?.sizeBytes ?: 0L,
                mimeType = image?.mimeType.orEmpty(),
                updatedAt = System.currentTimeMillis(),
                signingDeviceId = requireNotNull(deviceKey.deviceId),
                signingKeyId = deviceKey.keyId
            )
            check(ProfileAvatarProtocol.validate(manifest)) {
                "El manifiesto local de metadatos de perfil no es válido."
            }
            val signature = ProfileAvatarProtocol.sign(manifest, deviceKey.privateSeed)
            val encodedSignature = encodeProfileSignature(signature)
            store.saveProfileAvatarMetadata(
                StoredProfileAvatarMetadata(
                    identityRef = identityRef,
                    stateType = PROFILE_MANIFEST,
                    version = manifest.avatarVersion,
                    stateHash = manifest.hash(),
                    payloadJson = ProfileAvatarProtocol.manifestJson(manifest).toString(),
                    signature = encodedSignature
                )
            )
            val manifestSent = realtimeClient?.publishProfileAvatar(manifest, signature) == true
            recordProfileAvatarDiagnostic(
                "actualizacion_foto",
                if (manifestSent) "enviada" else "pendiente",
                "update_id=${manifest.updateId} version=${manifest.avatarVersion}"
            )
            if (!manifestSent) {
                Log.d(TAG, "El manifiesto de perfil quedó guardado para el próximo WebSocket.")
            }
        } finally {
            deviceKey.close()
        }
    }

    private suspend fun publishManifestWithCurrentSigner(
        stored: StoredProfileAvatarMetadata,
        ownerIdentityRef: String,
        deviceKey: StoredDeviceKey
    ): Boolean {
        val manifest = ProfileAvatarProtocol.parseManifest(JSONObject(stored.payloadJson)).copy(
            signingDeviceId = requireNotNull(deviceKey.deviceId),
            signingKeyId = deviceKey.keyId
        )
        val signature = ProfileAvatarProtocol.sign(manifest, deviceKey.privateSeed)
        require(manifest.hash() == stored.stateHash) {
            "El estado local del manifiesto de perfil no coincide con su huella."
        }
        require(ownerIdentityRef == manifest.identityRef)
        val encodedSignature = encodeProfileSignature(signature)
        requireNotNull(chatStore).saveProfileAvatarMetadata(
            stored.copy(
                payloadJson = ProfileAvatarProtocol.manifestJson(manifest).toString(),
                signature = encodedSignature
            )
        )
        val manifestSent = realtimeClient?.publishProfileAvatar(manifest, signature) == true
        recordProfileAvatarDiagnostic(
            "actualizacion_foto",
            if (manifestSent) "enviada" else "pendiente",
            "update_id=${manifest.updateId} version=${manifest.avatarVersion}"
        )
        if (!manifestSent) {
            Log.d(TAG, "El manifiesto de perfil quedó guardado para el próximo WebSocket.")
        }
        return manifestSent
    }

    private suspend fun requestKnownContactProfileMetadata() {
        val store = requireNotNull(chatStore)
        val ownerIdentityRef = localIdentityRef ?: return
        val serverUrl = realtimeServerUrl ?: return
        val token = realtimeSessionToken ?: return
        val client = realtimeClient ?: return
        store.profileAvatarContacts(ownerIdentityRef).forEach { contact ->
            try {
                val route = JChatApi.realtimeRoute(serverUrl, token, contact.remoteUserId)
                if (route.identityRef != contact.identityRef) {
                    Log.w(TAG, "La referencia global del contacto cambió; se omitió su sync de perfil.")
                    return@forEach
                }
                val known = store.profileAvatarMetadata(contact.identityRef, PROFILE_MANIFEST)
                val knownManifest = known?.let {
                    ProfileAvatarProtocol.parseManifest(JSONObject(it.payloadJson))
                }
                if (knownManifest?.status == "REMOVED") {
                    withContext(Dispatchers.IO) {
                        localProfilePhotoStore?.delete(serverUrl, contact.remoteUserId)
                    }
                }
                val localImageMatches = when {
                    knownManifest == null -> false
                    knownManifest.status == "REMOVED" -> true
                    else -> storedProfilePhotoMatches(
                        contact.remoteUserId,
                        knownManifest
                    )
                }
                val knownVersion = if (localImageMatches) known?.version ?: 0 else 0
                if (!client.requestProfileAvatarSync(
                        requestId = UUID.randomUUID().toString(),
                        ownerIdentityRef = contact.identityRef,
                        knownVersion = knownVersion,
                        knownManifestHash = if (localImageMatches) known?.stateHash.orEmpty() else ""
                    )
                ) {
                    Log.d(TAG, "La solicitud de perfil quedó pendiente hasta conectar el WebSocket.")
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (exception: Exception) {
                Log.w(TAG, "No se pudo solicitar el estado de perfil de un contacto.", exception)
            }
        }
    }

    private suspend fun requestProfileAvatarIfMissing(
        ownerIdentityRef: String,
        ownerUserId: String,
        manifest: ProfileAvatarManifest
    ) {
        if (manifest.status == "REMOVED") {
            val serverUrl = realtimeServerUrl ?: return
            withContext(Dispatchers.IO) {
                localProfilePhotoStore?.delete(serverUrl, ownerUserId)
            }
            return
        }
        if (storedProfilePhotoMatches(ownerUserId, manifest)) return
        requestProfileAvatarSync(ownerIdentityRef, 0, "")
    }

    private suspend fun storedProfilePhotoMatches(
        ownerUserId: String,
        manifest: ProfileAvatarManifest
    ): Boolean {
        val serverUrl = realtimeServerUrl ?: return false
        val photoStore = localProfilePhotoStore ?: return false
        return try {
            val localImage = withContext(Dispatchers.IO) {
                photoStore.metadata(serverUrl, ownerUserId)
            } ?: return false
            localImage.sizeBytes == manifest.imageSizeBytes &&
                localImage.sha256 == manifest.imageSha256
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (exception: Exception) {
            Log.w(TAG, "No se pudo verificar la copia local de la foto de perfil.", exception)
            false
        }
    }

    private fun requestProfileAvatarSync(
        ownerIdentityRef: String,
        knownVersion: Long,
        knownManifestHash: String
    ) {
        val client = realtimeClient ?: return
        if (!client.requestProfileAvatarSync(
                requestId = UUID.randomUUID().toString(),
                ownerIdentityRef = ownerIdentityRef,
                knownVersion = knownVersion,
                knownManifestHash = knownManifestHash
            )
        ) {
            Log.d(TAG, "La solicitud de la foto de perfil espera una conexión Realtime.")
        }
    }

    private suspend fun localProfileSigner(): Pair<String, StoredDeviceKey>? {
        ensureLocalRealtimeIdentity()
        val identityRef = localIdentityRef ?: return null
        val serverUrl = realtimeServerUrl ?: return null
        val remoteUserId = realtimeRemoteUserId ?: return null
        val store = requireNotNull(chatStore)
        val deviceKey = store.activeDeviceKey(serverUrl, remoteUserId, identityRef) ?: return null
        if (deviceKey.deviceId != localDeviceId ||
            deviceKey.identityRef != identityRef ||
            deviceKey.status != "ACTIVE" ||
            IdentityKeyService.deviceKeyId(deviceKey.publicKey) != deviceKey.keyId
        ) {
            deviceKey.close()
            error("La clave local de firma no corresponde al dispositivo Realtime activo.")
        }
        return identityRef to deviceKey
    }

    private fun encodeProfileSignature(signature: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(signature)

    private fun decodeProfileSignature(signature: String): ByteArray =
        Base64.getUrlDecoder().decode(signature)

    private suspend fun receiveProfileNameUpdate(
        event: RealtimeInboundEvent.ProfileNameUpdated
    ) {
        if (
            !event.ownerIdentityRef.startsWith("jchat:identity:v1:ed25519-sha256:") ||
            !event.username.matches(Regex("^[a-zA-Z0-9_]{3,50}$")) ||
            event.updatedAt <= 0
        ) {
            return
        }
        val accountId = activeAccountId ?: return
        val serverOrigin = realtimeServerUrl ?: return
        val store = chatStore ?: return

        if (event.ownerIdentityRef != localIdentityRef) {
            val updated = withContext(Dispatchers.IO) {
                store.updateContactUsername(
                    localAccountId = accountId,
                    serverOrigin = serverOrigin,
                    remoteUserId = event.ownerUserId,
                    contactIdentityRef = event.ownerIdentityRef,
                    username = event.username,
                    updatedAt = event.updatedAt
                )
            }
            if (updated && activeAccountId == accountId) {
                _conversations.value = visibleConversations(store, accountId)
            }
        }
        _profileNameUpdates.tryEmit(event)
    }

    private suspend fun receiveProfileAvatarPolicy(
        event: RealtimeInboundEvent.ProfileAvatarPolicyUpdate
    ) {
        val policy = event.policy
        val ownerUserId = event.ownerUserId ?: return
        if (!ProfileAvatarProtocol.validate(policy)) return
        val publicKey = trustedProfileSigningKey(
            ownerUserId = ownerUserId,
            ownerIdentityId = event.ownerIdentityId,
            ownerIdentityRef = policy.ownerIdentityRef,
            signerDeviceId = policy.signingDeviceId,
            signerKeyId = policy.signingKeyId
        ) ?: return
        if (!ProfileAvatarProtocol.verify(
                policy,
                publicKey,
                decodeProfileSignature(event.signature)
            )
        ) {
            Log.w(TAG, "Se rechazó una política de perfil con firma inválida.")
            return
        }
        val current = requireNotNull(chatStore).profileAvatarMetadata(
            policy.ownerIdentityRef,
            PROFILE_POLICY
        )
        if (!acceptsProfileVersion(
                current = current,
                version = policy.policyVersion,
                stateHash = policy.hash(),
                previousHash = policy.previousPolicyHash
            )
        ) {
            Log.w(TAG, "Se rechazó una política de perfil obsoleta o en conflicto.")
            return
        }
        requireNotNull(chatStore).saveProfileAvatarMetadata(
            StoredProfileAvatarMetadata(
                identityRef = policy.ownerIdentityRef,
                stateType = PROFILE_POLICY,
                version = policy.policyVersion,
                stateHash = policy.hash(),
                payloadJson = ProfileAvatarProtocol.policyJson(policy).toString(),
                signature = event.signature
            )
        )
        if (policy.ownerIdentityRef == localIdentityRef) {
            if (localDeviceId != null && policy.signingDeviceId != localDeviceId) {
                requireNotNull(chatStore).applyProfileAvatarPolicyRecipients(
                    policy.ownerIdentityRef,
                    policy.recipientIdentityRefs
                )
                recordProfileAvatarDiagnostic(
                    "politica_desde_otro_dispositivo",
                    "aplicada",
                    "policy_version=${policy.policyVersion} " +
                        "recipients=${policy.recipientIdentityRefs.size}"
                )
            } else {
                recordProfileAvatarDiagnostic(
                    "eco_de_politica_local",
                    "ignorado",
                    if (localDeviceId == null) {
                        "No se pudo confirmar el dispositivo firmante; se conserva la selección local."
                    } else {
                        "Se conserva la selección local del propietario."
                    }
                )
            }
        } else {
            val localRef = localIdentityRef ?: return
            val serverUrl = realtimeServerUrl ?: return
            if (localRef !in policy.recipientIdentityRefs) {
                withContext(Dispatchers.IO) {
                    localProfilePhotoStore?.delete(serverUrl, ownerUserId)
                }
                _profilePhotoRevision.update { it + 1 }
            } else {
                val manifestState = requireNotNull(chatStore).profileAvatarMetadata(
                    policy.ownerIdentityRef,
                    PROFILE_MANIFEST
                )
                if (manifestState == null) {
                    requestProfileAvatarSync(policy.ownerIdentityRef, 0, "")
                } else {
                    val manifest = ProfileAvatarProtocol.parseManifest(
                        JSONObject(manifestState.payloadJson)
                    )
                    requestProfileAvatarIfMissing(
                        policy.ownerIdentityRef,
                        ownerUserId,
                        manifest
                    )
                }
            }
        }
    }

    private suspend fun receiveProfileAvatarState(
        ownerIdentityId: String,
        ownerUserId: String?,
        manifest: ProfileAvatarManifest,
        manifestSignature: String,
        policy: ProfileAvatarPolicy,
        policySignature: String,
        imageBytes: String? = null,
        requestImageIfMissing: Boolean = false
    ) {
        val remoteUserId = ownerUserId ?: return
        val localRef = localIdentityRef ?: return
        if (manifest.identityRef != policy.ownerIdentityRef ||
            !ProfileAvatarProtocol.validate(manifest) ||
            !ProfileAvatarProtocol.validate(policy)
        ) return
        val policyKey = trustedProfileSigningKey(
            ownerUserId = remoteUserId,
            ownerIdentityId = ownerIdentityId,
            ownerIdentityRef = policy.ownerIdentityRef,
            signerDeviceId = policy.signingDeviceId,
            signerKeyId = policy.signingKeyId
        ) ?: return
        if (!ProfileAvatarProtocol.verify(
                policy,
                policyKey,
                decodeProfileSignature(policySignature)
            )
        ) {
            Log.w(TAG, "Se rechazó una política recibida con firma inválida.")
            return
        }
        val manifestKey = trustedProfileSigningKey(
            ownerUserId = remoteUserId,
            ownerIdentityId = ownerIdentityId,
            ownerIdentityRef = manifest.identityRef,
            signerDeviceId = manifest.signingDeviceId,
            signerKeyId = manifest.signingKeyId
        ) ?: return
        if (!ProfileAvatarProtocol.verify(
                manifest,
                manifestKey,
                decodeProfileSignature(manifestSignature)
            )
        ) {
            Log.w(TAG, "Se rechazó un manifiesto de perfil con firma inválida.")
            return
        }
        val localIsOwner = localRef == manifest.identityRef
        if (!localIsOwner && localRef !in policy.recipientIdentityRefs) {
            Log.w(TAG, "Se rechazó un manifiesto no autorizado para esta identidad.")
            return
        }

        val store = requireNotNull(chatStore)
        val storedPolicy = store.profileAvatarMetadata(policy.ownerIdentityRef, PROFILE_POLICY)
        val policyAccepted = acceptsProfileVersion(
            storedPolicy,
            policy.policyVersion,
            policy.hash(),
            policy.previousPolicyHash
        )
        if (!policyAccepted && storedPolicy?.stateHash != policy.hash()) {
            Log.w(TAG, "Se rechazó una política de perfil obsoleta al sincronizar.")
            return
        }
        if (policyAccepted) {
            store.saveProfileAvatarMetadata(
                StoredProfileAvatarMetadata(
                    identityRef = policy.ownerIdentityRef,
                    stateType = PROFILE_POLICY,
                    version = policy.policyVersion,
                    stateHash = policy.hash(),
                    payloadJson = ProfileAvatarProtocol.policyJson(policy).toString(),
                    signature = policySignature
                )
            )
        }
        val storedManifest = store.profileAvatarMetadata(manifest.identityRef, PROFILE_MANIFEST)
        if (!acceptsProfileVersion(
                storedManifest,
                manifest.avatarVersion,
                manifest.hash(),
                manifest.previousManifestHash
            )
        ) {
            Log.w(
                TAG,
                "Se rechazó una versión de foto regresiva o en conflicto " +
                    "identity_ref=${manifest.identityRef} version=${manifest.avatarVersion}"
            )
            return
        }
        val decodedImage = imageBytes?.let { encoded ->
            val bytes = try {
                Base64.getUrlDecoder().decode(encoded)
            } catch (exception: IllegalArgumentException) {
                Log.w(TAG, "Se rechazó una foto de perfil con Base64 inválido.", exception)
                return
            }
            if (manifest.status != "AVAILABLE" ||
                bytes.size.toLong() != manifest.imageSizeBytes ||
                ProfileAvatarProtocol.sha256Hex(bytes) != manifest.imageSha256
            ) {
                Log.w(TAG, "Se rechazó una foto de perfil que no coincide con su manifiesto.")
                return
            }
            bytes
        }
        val serverUrl = realtimeServerUrl ?: return
        if (manifest.status == "REMOVED") {
            withContext(Dispatchers.IO) {
                localProfilePhotoStore?.delete(serverUrl, remoteUserId)
            }
            _profilePhotoRevision.update { it + 1 }
        } else if (decodedImage != null) {
            if (!storedProfilePhotoMatches(remoteUserId, manifest)) {
                requireNotNull(localProfilePhotoStore) {
                    "El almacenamiento local de fotos de perfil no está disponible."
                }.saveReceivedJpeg(
                    serverUrl,
                    remoteUserId,
                    decodedImage,
                    manifest.imageSizeBytes,
                    manifest.imageSha256
                )
                _profilePhotoRevision.update { it + 1 }
            }
        }
        store.saveProfileAvatarMetadata(
            StoredProfileAvatarMetadata(
                identityRef = manifest.identityRef,
                stateType = PROFILE_MANIFEST,
                version = manifest.avatarVersion,
                stateHash = manifest.hash(),
                payloadJson = ProfileAvatarProtocol.manifestJson(manifest).toString(),
                signature = manifestSignature
            )
        )
        if (requestImageIfMissing && manifest.status == "AVAILABLE") {
            requestProfileAvatarIfMissing(
                manifest.identityRef,
                remoteUserId,
                manifest
            )
        }
    }

    private suspend fun respondToProfileAvatarSync(
        event: RealtimeInboundEvent.ProfileAvatarSyncRequest
    ) {
        val ownerIdentityRef = localIdentityRef ?: return
        val isOwnerDevice = event.requesterIdentityRef == ownerIdentityRef
        if (!isOwnerDevice) {
            if (!requireNotNull(chatStore).profileAvatarSharingEnabled(
                    activeAccountId ?: return,
                    ownerIdentityRef
                )
            ) return
        }
        val policyState = requireNotNull(chatStore).profileAvatarMetadata(
            ownerIdentityRef,
            PROFILE_POLICY
        ) ?: return
        val policy = ProfileAvatarProtocol.parsePolicy(JSONObject(policyState.payloadJson))
        if (!isOwnerDevice && event.requesterIdentityRef !in policy.recipientIdentityRefs) return
        var manifestState = requireNotNull(chatStore).profileAvatarMetadata(
            ownerIdentityRef,
            PROFILE_MANIFEST
        )
        if (manifestState == null) {
            val serverUrl = realtimeServerUrl ?: return
            val remoteUserId = realtimeRemoteUserId ?: return
            val localImage = withContext(Dispatchers.IO) {
                localProfilePhotoStore?.metadata(serverUrl, remoteUserId)
            }
            if (localImage == null) return
            updateLocalProfileManifest(
                image = localImage,
                isInitialLoad = false
            )
            manifestState = requireNotNull(chatStore).profileAvatarMetadata(
                ownerIdentityRef,
                PROFILE_MANIFEST
            )
        }
        manifestState ?: return
        val signer = localProfileSigner() ?: return
        val (identityRef, deviceKey) = signer
        try {
            if (identityRef != ownerIdentityRef) return
            val manifest = ProfileAvatarProtocol.parseManifest(
                JSONObject(manifestState.payloadJson)
            ).copy(
                signingDeviceId = requireNotNull(deviceKey.deviceId),
                signingKeyId = deviceKey.keyId
            )
            val signature = ProfileAvatarProtocol.sign(manifest, deviceKey.privateSeed)
            require(manifest.hash() == manifestState.stateHash) {
                "El estado local del manifiesto no coincide con su huella."
            }
            val serverUrl = realtimeServerUrl ?: return
            val remoteUserId = realtimeRemoteUserId ?: return
            val imageBytes = if (manifest.status == "AVAILABLE") {
                withContext(Dispatchers.IO) {
                    localProfilePhotoStore?.readOptimizedJpeg(serverUrl, remoteUserId)
                } ?: return
            } else {
                null
            }
            if (imageBytes != null &&
                (imageBytes.size.toLong() != manifest.imageSizeBytes ||
                    ProfileAvatarProtocol.sha256Hex(imageBytes) != manifest.imageSha256)
            ) {
                error("La foto local no coincide con el manifiesto que se va a compartir.")
            }
            requireNotNull(chatStore).saveProfileAvatarMetadata(
                manifestState.copy(
                    payloadJson = ProfileAvatarProtocol.manifestJson(manifest).toString(),
                    signature = encodeProfileSignature(signature)
                )
            )
            val responseSent = realtimeClient?.respondProfileAvatarSync(
                event.requestId,
                manifest,
                signature,
                imageBytes
            ) == true
            recordProfileAvatarDiagnostic(
                "respuesta_local",
                if (responseSent) "enviada" else "pendiente",
                "request_id=${event.requestId} " +
                    "device=...${event.requesterDeviceId.takeLast(8)}"
            )
        } finally {
            deviceKey.close()
        }
    }

    private suspend fun trustedProfileSigningKey(
        ownerUserId: String,
        ownerIdentityId: String,
        ownerIdentityRef: String,
        signerDeviceId: String,
        signerKeyId: String
    ): ByteArray? {
        val serverUrl = realtimeServerUrl ?: return null
        val token = realtimeSessionToken ?: return null
        val route = JChatApi.realtimeRoute(serverUrl, token, ownerUserId)
        if (route.identityId != ownerIdentityId || route.identityRef != ownerIdentityRef) {
            Log.w(TAG, "La ruta autenticada no coincide con la identidad firmante.")
            return null
        }
        val device = route.activeDevices.firstOrNull {
            it.deviceId == signerDeviceId && it.status == "ACTIVE"
        } ?: return null
        val publicKey = Base64.getUrlDecoder().decode(device.signingPublicKey)
        if (IdentityKeyService.deviceKeyId(publicKey) != signerKeyId) return null
        return publicKey
    }

    private fun acceptsProfileVersion(
        current: StoredProfileAvatarMetadata?,
        version: Long,
        stateHash: String,
        previousHash: String
    ): Boolean = ProfileAvatarProtocol.acceptsVersion(
        currentVersion = current?.version,
        currentHash = current?.stateHash,
        version = version,
        stateHash = stateHash,
        previousHash = previousHash
    )

    private fun refreshActiveConversation(store: SqlCipherChatStore, accountId: String) {
        if (activeAccountId == accountId) {
            activeConversationId?.let { conversationId ->
                messagesRevision += 1
                _messages.value = store.messages(conversationId)
            }
            _conversations.value = visibleConversations(store, accountId)
        }
    }

    private fun buildMessageDiagnostic(
        messageId: String,
        state: String,
        detail: String,
        recipientIdentityId: String?,
        recipientDeviceId: String?,
        gatewayStatus: String? = null
    ): String = buildString {
        appendLine("JChat message delivery diagnostic")
        appendLine("captured_at_utc=${Instant.now()}")
        appendLine("message_id=$messageId")
        appendLine("state=$state")
        appendLine("detail=$detail")
        appendLine("recipient_identity_id=${recipientIdentityId ?: "unresolved"}")
        appendLine("recipient_device_id=${recipientDeviceId ?: "unresolved"}")
        gatewayStatus?.let { appendLine("gateway_status=$it") }
    }.trim()

    private companion object {
        const val TAG = "JChatMessaging"
        const val MAX_MESSAGE_DELETION_DIAGNOSTICS = 20
        const val MAX_MESSAGE_DELETION_DIAGNOSTIC_LENGTH = 180
        const val MAX_FILE_TRANSFER_DIAGNOSTICS = 10
        const val MAX_FILE_TRANSFER_RECENT_EVENTS = 12
        const val MAX_FILE_TRANSFER_EVENT_LENGTH = 600
        const val MAX_FILE_TRANSFER_DETAIL_LENGTH = 6_000
        const val MAX_FILE_TRANSFER_STACK_TRACE_LENGTH = 4_000
        const val MAX_FILE_TRANSFER_REALTIME_DIAGNOSTIC_LENGTH = 6_000
        const val MESSAGE_DELETE_WINDOW_MILLIS = 60L * 60L * 60L * 1_000L
        const val HISTORY_TRANSFER_WINDOW = 4
        const val HISTORY_TRANSFER_MAX_ATTEMPTS = 8
        const val HISTORY_TRANSFER_RETRY_INTERVAL_MILLIS = 1_000L
        const val HISTORY_TRANSFER_RETRY_AFTER_MILLIS = 3_000L
        const val HISTORY_SYNC_POLL_INTERVAL_MILLIS = 5_000L
        const val PROFILE_POLICY = "POLICY"
        const val PROFILE_MANIFEST = "MANIFEST"
        const val FILE_TRANSFER_RETENTION_MILLIS = 7L * 24 * 60 * 60 * 1_000
        const val FILE_TRANSFER_IDLE_TIMEOUT_MILLIS = 24L * 60 * 60 * 1_000
    }
}
