package com.example.jchat.core.navigation

import androidx.lifecycle.ViewModel
import com.example.jchat.data.mock.ChatMessage
import com.example.jchat.data.mock.MockData
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class AppViewModel : ViewModel() {
    private val _darkTheme = MutableStateFlow<Boolean?>(true)
    val darkTheme: StateFlow<Boolean?> = _darkTheme.asStateFlow()
    private val _dynamicColors = MutableStateFlow(false)
    val dynamicColors: StateFlow<Boolean> = _dynamicColors.asStateFlow()
    private val _messages = MutableStateFlow(MockData.messages)
    val messages: StateFlow<List<ChatMessage>> = _messages.asStateFlow()
    fun setDarkTheme(enabled: Boolean?) { _darkTheme.value = enabled }
    fun setDynamicColors(enabled: Boolean) { _dynamicColors.value = enabled }
    fun send(text: String) {
        if (text.isBlank()) return
        _messages.value = _messages.value + ChatMessage("local-${_messages.value.size}", text.trim(), "ahora", true)
    }
}
