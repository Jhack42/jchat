package com.example.jchat.core.navigation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import android.util.Log
import com.example.jchat.data.local.LocalConversation
import com.example.jchat.data.local.LocalMessage
import com.example.jchat.data.local.ConversationSettings
import com.example.jchat.data.local.SqlCipherChatStore
import com.example.jchat.data.auth.JChatApi
import com.example.jchat.data.auth.IdentityProtocol
import com.example.jchat.data.auth.IdentityKeyService
import com.example.jchat.data.auth.RemoteIdentityStatus
import com.example.jchat.data.auth.RealtimeMessagePolicy
import com.example.jchat.data.realtime.RealtimeInboundEvent
import com.example.jchat.data.realtime.RealtimePresenceClient
import com.example.jchat.data.realtime.RealtimeSendResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.Base64
import java.time.Instant

class AppViewModel : ViewModel() {
    private var chatStore: SqlCipherChatStore? = null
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
    private var messagesJob: Job? = null
    private var realtimeClient: RealtimePresenceClient? = null
    private var realtimeServerUrl: String? = null
    private var realtimeSessionToken: String? = null
    private var onRealtimeSessionTokenUpdated: ((String) -> Unit)? = null
    private var realtimeRemoteUserId: String? = null
    private var localIdentityId: String? = null
    private var localDeviceId: String? = null
    private var activeConversationId: String? = null
    private var messagesRevision = 0L
    private val _realtimeMessagePolicy = MutableStateFlow<RealtimeMessagePolicy?>(null)
    val realtimeMessagePolicy: StateFlow<RealtimeMessagePolicy?> =
        _realtimeMessagePolicy.asStateFlow()

    fun attachLocalStore(store: SqlCipherChatStore, accountId: String?) {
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
        title: String
    ): String {
        require(activeAccountId == localAccountId) { "La cuenta activa cambió." }
        val store = checkNotNull(chatStore) { "El almacenamiento local no está listo." }
        val route = ensureRealtimeRouteForUser(serverOrigin, remoteUserId)
        val conversationId = withContext(Dispatchers.IO) {
            store.startDirectConversation(
                serverOrigin = serverOrigin,
                remoteUserId = remoteUserId,
                title = title,
                localAccountId = localAccountId,
                peerIdentityId = route?.identityId,
                peerDeviceId = route?.deviceId
            )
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

    fun updateConversationSettings(conversationId: String, settings: ConversationSettings) {
        val accountId = activeAccountId ?: return
        viewModelScope.launch(Dispatchers.IO) {
            _conversationSettingsError.value = null
            try {
                val store = requireNotNull(chatStore)
                store.updateConversationSettings(conversationId, settings)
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
                    plaintext = text,
                    encryptedEnvelope = text.toByteArray(Charsets.UTF_8),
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
                            .encodeToString(text.toByteArray(Charsets.UTF_8)),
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
                    val plaintext = try {
                        String(
                            Base64.getUrlDecoder().decode(event.encryptedPayload),
                            Charsets.UTF_8
                        )
                    } catch (_: Exception) {
                        return@launch
                    }
                    store.saveMessage(
                        messageId = event.messageId,
                        conversationId = conversation.id,
                        senderIdentityRef = event.senderIdentityId,
                        senderDeviceId = event.senderDeviceId,
                        createdAt = event.clientCreatedAt ?: System.currentTimeMillis(),
                        plaintext = plaintext,
                        encryptedEnvelope = Base64.getUrlDecoder().decode(event.encryptedPayload),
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
                }
            } catch (exception: Exception) {
                Log.w(TAG, "No se pudo procesar un evento Realtime.", exception)
            }
        }
    }

    fun markVisibleMessagesRead(conversationId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val store = requireNotNull(chatStore)
            val messages = store.messages(conversationId)
            messages.filter { !it.isMine && it.readAt == null }.forEach { message ->
                val deviceId = message.senderDeviceId ?: return@forEach
                store.markMessageRead(message.id)
                realtimeClient?.markRead(message.id, message.senderIdentityRef, deviceId)
                Log.i(TAG, "MESSAGE_READ_SENT message_id=${message.id}")
            }
            if (activeAccountId != null) refreshActiveConversation(store, activeAccountId!!)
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
        if (!localIdentityId.isNullOrBlank() && !localDeviceId.isNullOrBlank()) return
        val serverUrl = realtimeServerUrl ?: return
        val token = realtimeSessionToken ?: return
        val identity = JChatApi.currentIdentity(serverUrl, token)
        localIdentityId = identity.identityId
        localDeviceId = identity.sessionDeviceId
    }

    private fun refreshActiveConversation(store: SqlCipherChatStore, accountId: String) {
        val conversationId = activeConversationId ?: return
        if (activeAccountId == accountId) {
            messagesRevision += 1
            _messages.value = store.messages(conversationId)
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
    }
}
