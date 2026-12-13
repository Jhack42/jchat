package com.example.jchat.core.navigation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.jchat.data.local.LocalConversation
import com.example.jchat.data.local.LocalMessage
import com.example.jchat.data.local.ConversationSettings
import com.example.jchat.data.local.SqlCipherChatStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

class AppViewModel : ViewModel() {
    private var chatStore: SqlCipherChatStore? = null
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

    fun attachLocalStore(store: SqlCipherChatStore) {
        if (chatStore === store) return
        chatStore = store
        refreshConversations()
    }

    fun setDarkTheme(enabled: Boolean?) { _darkTheme.value = enabled }
    fun setDynamicColors(enabled: Boolean) { _dynamicColors.value = enabled }

    fun refreshConversations() {
        viewModelScope.launch(Dispatchers.IO) {
            _conversations.value = requireNotNull(chatStore).conversations()
        }
    }

    suspend fun startDirectConversation(
        serverOrigin: String,
        remoteUserId: String,
        title: String
    ): String {
        val store = checkNotNull(chatStore) { "El almacenamiento local no está listo." }
        val conversationId = withContext(Dispatchers.IO) {
            store.startDirectConversation(serverOrigin, remoteUserId, title)
        }
        _conversations.value = withContext(Dispatchers.IO) { store.conversations() }
        return conversationId
    }

    fun loadMessages(conversationId: String) {
        _messages.value = emptyList()
        messagesJob?.cancel()
        messagesJob = viewModelScope.launch(Dispatchers.IO) {
            _messages.value = requireNotNull(chatStore).messages(conversationId)
        }
    }

    fun updateConversationSettings(conversationId: String, settings: ConversationSettings) {
        viewModelScope.launch(Dispatchers.IO) {
            _conversationSettingsError.value = null
            try {
                val store = requireNotNull(chatStore)
                store.updateConversationSettings(conversationId, settings)
                _conversations.value = store.conversations()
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

        viewModelScope.launch(Dispatchers.IO) {
            val store = requireNotNull(chatStore)
            val createdAt = System.currentTimeMillis()
            store.saveMessage(
                messageId = UUID.randomUUID().toString(),
                conversationId = conversationId,
                senderIdentityRef = "local",
                createdAt = createdAt,
                plaintext = text,
                encryptedEnvelope = text.toByteArray(Charsets.UTF_8),
                deliveryState = "QUEUED",
                isMine = true
            )
            _messages.value = store.messages(conversationId)
            _conversations.value = store.conversations()
        }
    }
}
