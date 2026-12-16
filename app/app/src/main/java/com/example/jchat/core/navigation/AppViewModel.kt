package com.example.jchat.core.navigation

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import android.util.Log
import com.example.jchat.data.local.LocalConversation
import com.example.jchat.data.local.LocalMessage
import com.example.jchat.data.local.ChatMessagePayload
import com.example.jchat.data.local.ConversationSettings
import com.example.jchat.data.local.StoredDeviceKey
import com.example.jchat.data.local.StoredProfileAvatarMetadata
import com.example.jchat.data.local.SqlCipherChatStore
import com.example.jchat.data.auth.JChatApi
import com.example.jchat.data.auth.IdentityProtocol
import com.example.jchat.data.auth.IdentityKeyService
import com.example.jchat.data.auth.RemoteIdentityStatus
import com.example.jchat.data.auth.RealtimeMessagePolicy
import com.example.jchat.data.realtime.RealtimeInboundEvent
import com.example.jchat.data.realtime.RealtimePresenceClient
import com.example.jchat.data.realtime.RealtimeSendResult
import com.example.jchat.data.realtime.ProfileAvatarManifest
import com.example.jchat.data.realtime.ProfileAvatarPolicy
import com.example.jchat.data.realtime.ProfileAvatarProtocol
import com.example.jchat.data.media.LocalProfileImageMetadata
import com.example.jchat.data.media.LocalProfilePhotoStore
import com.example.jchat.data.push.ChatNotificationPublisher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.Base64
import java.time.Instant
import org.json.JSONObject

class AppViewModel : ViewModel() {
    private var chatStore: SqlCipherChatStore? = null
    private var localProfilePhotoStore: LocalProfilePhotoStore? = null
    private var activeAccountId: String? = null
    private val _darkTheme = MutableStateFlow<Boolean?>(true)
    val darkTheme: StateFlow<Boolean?> = _darkTheme.asStateFlow()
    private val _dynamicColors = MutableStateFlow(false)
    val dynamicColors: StateFlow<Boolean> = _dynamicColors.asStateFlow()
    private val _conversations = MutableStateFlow<List<LocalConversation>>(emptyList())
    val conversations: StateFlow<List<LocalConversation>> = _conversations.asStateFlow()
    private val _messages = MutableStateFlow<List<LocalMessage>>(emptyList())
    val messages: StateFlow<List<LocalMessage>> = _messages.asStateFlow()
    private val _messageSendError = MutableStateFlow<String?>(null)
    val messageSendError: StateFlow<String?> = _messageSendError.asStateFlow()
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
    private var messagesRevision = 0L
    private val _realtimeMessagePolicy = MutableStateFlow<RealtimeMessagePolicy?>(null)
    val realtimeMessagePolicy: StateFlow<RealtimeMessagePolicy?> =
        _realtimeMessagePolicy.asStateFlow()

    fun attachLocalStore(
        store: SqlCipherChatStore,
        accountId: String?,
        profilePhotoStore: LocalProfilePhotoStore
    ) {
        localProfilePhotoStore = profilePhotoStore
        if (chatStore === store && activeAccountId == accountId) return
        chatStore = store
        activeAccountId = accountId
        refreshConversations()
    }

    fun setActiveAccount(accountId: String) {
        if (activeAccountId == accountId) return
        activeAccountId = accountId
        _messages.value = emptyList()
        refreshConversations()
    }

    fun setDarkTheme(enabled: Boolean?) { _darkTheme.value = enabled }
    fun setDynamicColors(enabled: Boolean) { _dynamicColors.value = enabled }

    fun refreshConversations() {
        val accountId = activeAccountId ?: run {
            _conversations.value = emptyList()
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val conversations = requireNotNull(chatStore).conversations(accountId)
            if (activeAccountId == accountId) _conversations.value = conversations
        }
    }

    suspend fun startDirectConversation(
        serverOrigin: String,
        localAccountId: String,
        remoteUserId: String,
        title: String,
        email: String
    ): String {
        require(activeAccountId == localAccountId) { "La cuenta activa cambió." }
        val store = checkNotNull(chatStore) { "El almacenamiento local no está listo." }
        ensureLocalRealtimeIdentity()
        val route = ensureRealtimeRouteForUser(serverOrigin, remoteUserId)
        val conversationId = withContext(Dispatchers.IO) {
            val id = store.startDirectConversation(
                serverOrigin = serverOrigin,
                remoteUserId = remoteUserId,
                title = title,
                localAccountId = localAccountId,
                peerIdentityId = route?.identityId,
                peerDeviceId = route?.deviceId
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
            store.conversations(localAccountId)
        }
        if (activeAccountId == localAccountId) _conversations.value = conversations
        return conversationId
    }

    fun loadMessages(conversationId: String) {
        activeConversationId = conversationId
        _messages.value = emptyList()
        messagesJob?.cancel()
        val revision = messagesRevision
        messagesJob = viewModelScope.launch(Dispatchers.IO) {
            val loaded = requireNotNull(chatStore).messages(conversationId)
            if (activeConversationId == conversationId && messagesRevision == revision) {
                _messages.value = loaded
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
                val conversations = store.conversations(accountId)
                if (activeAccountId == accountId) _conversations.value = conversations
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                _conversationSettingsError.value =
                    exception.message ?: "No se pudieron guardar los ajustes del chat."
            }
        }
    }

    fun sendMessage(conversationId: String, plaintext: String) {
        val text = plaintext.trim()
        if (text.isEmpty()) return
        sendPayload(conversationId, text, text.toByteArray(Charsets.UTF_8))
    }

    fun sendImage(conversationId: String, jpeg: ByteArray) {
        val payload = try {
            ChatMessagePayload.encodeImage(jpeg)
        } catch (exception: IllegalArgumentException) {
            _messageSendError.value = exception.message ?: "No se pudo preparar la imagen."
            return
        }
        sendPayload(conversationId, ChatMessagePayload.IMAGE_PLACEHOLDER, payload)
    }

    suspend fun loadImageAttachment(messageId: String): ByteArray? =
        withContext(Dispatchers.IO) {
            chatStore?.imageAttachment(messageId)
        }

    private fun sendPayload(conversationId: String, displayText: String, payload: ByteArray) {
        val accountId = activeAccountId ?: return

        viewModelScope.launch(Dispatchers.IO) {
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
                val initialDiagnostic = buildMessageDiagnostic(
                    messageId = messageId,
                    state = "QUEUED",
                    detail = "Mensaje guardado localmente; esperando envío al gateway.",
                    recipientIdentityId = conversation.peerIdentityId,
                    recipientDeviceId = conversation.peerDeviceId
                )
                val inserted = store.saveMessage(
                    messageId = messageId,
                    conversationId = conversationId,
                    senderIdentityRef = "local",
                    senderDeviceId = senderDeviceId,
                    createdAt = createdAt,
                    plaintext = displayText,
                    encryptedEnvelope = payload,
                    deliveryState = "PENDING",
                    isMine = true,
                    deliveryDiagnostic = initialDiagnostic,
                    clientCreatedAt = createdAt,
                    senderSequence = senderSequence
                )
                if (!inserted) {
                    Log.w(TAG, "MESSAGE_DUPLICATE_LOCAL message_id=$messageId")
                    if (activeAccountId == accountId) {
                        messagesRevision += 1
                        _messages.value = store.messages(conversationId)
                        _conversations.value = store.conversations(accountId)
                    }
                    return@launch
                }
                messagesRevision += 1
                if (activeAccountId == accountId) {
                    _messages.value = store.messages(conversationId)
                    _conversations.value = store.conversations(accountId)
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
                        senderSequence = senderSequence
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
                    _conversations.value = store.conversations(accountId)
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
                        _conversations.value = currentStore.conversations(accountId)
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
        realtimeServerUrl = serverUrl
        realtimeSessionToken = sessionToken
        realtimeClient = client
        realtimeRemoteUserId = remoteUserId
        onRealtimeSessionTokenUpdated = onSessionTokenUpdated
        viewModelScope.launch(Dispatchers.IO) {
            ensureLocalRealtimeIdentity()
            synchronizeRealtimeRoutes()
            refreshRealtimeMessagePolicy()
        }
    }

    fun onRealtimeConnected() {
        flushPendingMessages()
        viewModelScope.launch(Dispatchers.IO) {
            try {
                ensureLocalRealtimeIdentity()
                publishCurrentProfileMetadata()
                requestKnownContactProfileMetadata()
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

    fun onRealtimeEvent(event: RealtimeInboundEvent) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val store = requireNotNull(chatStore)
                val accountId = activeAccountId ?: return@launch
                when (event) {
                    is RealtimeInboundEvent.Delivery -> {
                    var conversation =
                        store.conversationForPeerIdentity(accountId, event.senderIdentityId)
                    if (conversation == null) {
                        synchronizeRealtimeRoutes()
                        conversation =
                            store.conversationForPeerIdentity(accountId, event.senderIdentityId)
                    }
                    if (conversation == null) {
                        Log.w(
                            TAG,
                            "MESSAGE_DROPPED_UNKNOWN_SENDER identity_id=${event.senderIdentityId}"
                        )
                        return@launch
                    }
                    val payload = try {
                        Base64.getUrlDecoder().decode(event.encryptedPayload)
                    } catch (_: Exception) {
                        return@launch
                    }
                    val plaintext = ChatMessagePayload.displayText(payload)
                    store.saveMessage(
                        messageId = event.messageId,
                        conversationId = conversation.id,
                        senderIdentityRef = event.senderIdentityId,
                        senderDeviceId = event.senderDeviceId,
                        createdAt = event.clientCreatedAt ?: System.currentTimeMillis(),
                        plaintext = plaintext,
                        encryptedEnvelope = payload,
                        deliveryState = "DELIVERED",
                        isMine = false,
                        clientCreatedAt = event.clientCreatedAt ?: System.currentTimeMillis(),
                        senderSequence = event.senderSequence,
                        acceptedAt = event.acceptedAt,
                        deliveredAt = System.currentTimeMillis()
                    )
                    realtimeClient?.acknowledge(
                        event.messageId,
                        event.senderIdentityId,
                        event.senderDeviceId
                    )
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
                        respondToProfileAvatarSync(event)
                    }
                    is RealtimeInboundEvent.ProfileAvatarSyncStatus -> {
                        Log.i(
                            TAG,
                            "PROFILE_AVATAR_SYNC_STATUS request_id=${event.requestId} " +
                                "status=${event.status}"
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
                }
            } catch (exception: Exception) {
                Log.w(TAG, "No se pudo procesar un evento Realtime.", exception)
            }
        }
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
                    val result = client.sendAndAwaitAcknowledgment(
                        packet.messageId,
                        conversation.id,
                        route.identityId,
                        route.deviceId,
                        Base64.getUrlEncoder().withoutPadding()
                            .encodeToString(packet.encryptedEnvelope),
                        packet.createdAt,
                        packet.senderSequence ?: 0L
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
        if (!localIdentityId.isNullOrBlank() &&
            !localDeviceId.isNullOrBlank() &&
            !localIdentityRef.isNullOrBlank()
        ) return
        val serverUrl = realtimeServerUrl ?: return
        val token = realtimeSessionToken ?: return
        val identity = JChatApi.currentIdentity(serverUrl, token)
        localIdentityId = identity.identityId
        localDeviceId = identity.sessionDeviceId
        localIdentityRef = identity.identityRef
    }

    private suspend fun publishCurrentProfileMetadata() {
        val signer = localProfileSigner() ?: return
        val (identityRef, deviceKey) = signer
        try {
            publishLocalProfilePolicy(identityRef, deviceKey)
            val store = requireNotNull(chatStore)
            var storedManifest = store.profileAvatarMetadata(identityRef, PROFILE_MANIFEST)
            if (storedManifest == null) {
                val accountId = activeAccountId ?: return
                val serverUrl = realtimeServerUrl ?: return
                val remoteUserId = realtimeRemoteUserId ?: return
                val localImage = localProfilePhotoStore?.metadata(serverUrl, remoteUserId)
                updateLocalProfileManifest(
                    localImage,
                    isInitialLoad = false
                )
                storedManifest = store.profileAvatarMetadata(identityRef, PROFILE_MANIFEST)
            }
            storedManifest?.let { publishManifestWithCurrentSigner(it, identityRef, deviceKey) }
        } finally {
            deviceKey.close()
        }
    }

    private suspend fun publishLocalProfilePolicy() {
        val signer = localProfileSigner() ?: return
        val (identityRef, deviceKey) = signer
        try {
            publishLocalProfilePolicy(identityRef, deviceKey)
        } finally {
            deviceKey.close()
        }
    }

    private suspend fun publishLocalProfilePolicy(
        identityRef: String,
        deviceKey: StoredDeviceKey
    ) {
        val store = requireNotNull(chatStore)
        val accountId = activeAccountId ?: return
        val previous = store.profileAvatarMetadata(identityRef, PROFILE_POLICY)
        val previousPolicy = previous?.let {
            ProfileAvatarProtocol.parsePolicy(JSONObject(it.payloadJson))
        }
        val sharingEnabled = store.profileAvatarSharingEnabled(accountId, identityRef)
        val recipients = if (!sharingEnabled) {
            emptyList()
        } else {
            val desired = previousPolicy?.recipientIdentityRefs.orEmpty().toMutableSet()
            store.profileAvatarContacts(identityRef).forEach { contact ->
                if (contact.allowed) desired.add(contact.identityRef)
                else desired.remove(contact.identityRef)
            }
            desired.sorted()
        }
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
        if (realtimeClient?.publishProfileAvatarPolicy(policy, signature) == false) {
            Log.d(TAG, "La política de perfil quedó guardada para el próximo WebSocket.")
        }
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
            if (realtimeClient?.publishProfileAvatar(manifest, signature) == false) {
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
    ) {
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
        if (realtimeClient?.publishProfileAvatar(manifest, signature) == false) {
            Log.d(TAG, "El manifiesto de perfil quedó guardado para el próximo WebSocket.")
        }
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
            val store = requireNotNull(chatStore)
            store.applyProfileAvatarPolicyRecipients(
                policy.ownerIdentityRef,
                policy.recipientIdentityRefs
            )
            activeAccountId?.let { accountId ->
                store.setProfileAvatarSharingEnabled(
                    accountId,
                    policy.ownerIdentityRef,
                    policy.recipientIdentityRefs.isNotEmpty()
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
            realtimeClient?.respondProfileAvatarSync(
                event.requestId,
                manifest,
                signature,
                imageBytes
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
            _conversations.value = store.conversations(accountId)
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
        const val PROFILE_POLICY = "POLICY"
        const val PROFILE_MANIFEST = "MANIFEST"
    }
}
