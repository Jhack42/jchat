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
import com.example.jchat.data.realtime.RealtimeInboundEvent
import com.example.jchat.data.realtime.RealtimePresenceClient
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
        val conversationId = withContext(Dispatchers.IO) {
            store.startDirectConversation(serverOrigin, remoteUserId, title, localAccountId)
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
        messagesJob = viewModelScope.launch(Dispatchers.IO) {
            _messages.value = requireNotNull(chatStore).messages(conversationId)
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
            try {
                val store = requireNotNull(chatStore)
                val conversation = store.conversations(accountId)
                    .firstOrNull { it.id == conversationId }
                    ?: return@launch
                val createdAt = System.currentTimeMillis()
                val messageId = UUID.randomUUID().toString()
                store.saveMessage(
                    messageId = messageId,
                    conversationId = conversationId,
                    senderIdentityRef = "local",
                    senderDeviceId = localDeviceId,
                    createdAt = createdAt,
                    plaintext = text,
                    encryptedEnvelope = text.toByteArray(Charsets.UTF_8),
                    deliveryState = "QUEUED",
                    isMine = true
                )
                Log.i(TAG, "MESSAGE_CREATED message_id=$messageId")
                Log.i(TAG, "MESSAGE_SERIALIZED message_id=$messageId")
                ensureLocalRealtimeIdentity()
                val route = ensureRealtimeRoute(store, conversation, accountId)
                if (route != null) {
                    realtimeClient?.send(
                        messageId = messageId,
                        recipientIdentityId = route.identityId,
                        recipientDeviceId = route.deviceId,
                        encryptedPayload = Base64.getUrlEncoder().withoutPadding()
                            .encodeToString(text.toByteArray(Charsets.UTF_8))
                    )?.also { sent ->
                        if (sent) Log.i(TAG, "MESSAGE_SENT_TO_GATEWAY message_id=$messageId")
                    }
                }
                if (activeAccountId == accountId) {
                    _messages.value = store.messages(conversationId)
                    _conversations.value = store.conversations(accountId)
                }
            } catch (exception: Exception) {
                Log.w(TAG, "No se pudo enviar el mensaje; se conserva en cola.", exception)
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
                    val conversation = store.conversationForPeerIdentity(accountId, event.senderIdentityId)
                        ?: return@launch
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
                        createdAt = System.currentTimeMillis(),
                        plaintext = plaintext,
                        encryptedEnvelope = Base64.getUrlDecoder().decode(event.encryptedPayload),
                        deliveryState = "DELIVERED",
                        isMine = false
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
                        "accepted" -> "SENT"
                        "delivered" -> "DELIVERED"
                        "duplicate_or_invalid", "recipient_offline" -> "QUEUED"
                        else -> "FAILED"
                    }
                    store.updateDeliveryState(event.messageId, deliveryState)
                    Log.i(TAG, "MESSAGE_ACKNOWLEDGED message_id=${event.messageId} status=${event.status}")
                    refreshActiveConversation(store, accountId)
                    }
                    is RealtimeInboundEvent.Read -> {
                    store.markMessageRead(event.messageId)
                    Log.i(TAG, "MESSAGE_READ message_id=${event.messageId}")
                    refreshActiveConversation(store, accountId)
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
                    val route = if (
                        !packet.recipientIdentityId.isNullOrBlank() &&
                        !packet.recipientDeviceId.isNullOrBlank()
                    ) {
                        com.example.jchat.data.auth.RealtimeRoute(
                            packet.recipientIdentityId,
                            "",
                            packet.recipientDeviceId,
                            ""
                        )
                    } else {
                        ensureRealtimeRoute(store, conversation, accountId) ?: return@forEach
                    }
                    client.send(
                        packet.messageId,
                        route.identityId,
                        route.deviceId,
                        Base64.getUrlEncoder().withoutPadding().encodeToString(packet.encryptedEnvelope)
                    )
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
        val identityId = conversation.peerIdentityId
        val deviceId = conversation.peerDeviceId
        if (!identityId.isNullOrBlank() && !deviceId.isNullOrBlank()) {
            return com.example.jchat.data.auth.RealtimeRoute(identityId, "", deviceId, "")
        }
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
            localAccountId = accountId
        )
        return route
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
            _messages.value = store.messages(conversationId)
            _conversations.value = store.conversations(accountId)
        }
    }

    private companion object {
        const val TAG = "JChatMessaging"
    }
}
