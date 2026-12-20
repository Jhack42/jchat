package com.example.jchat

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.jchat.data.push.CallNotificationPublisher
import com.example.jchat.core.navigation.AppViewModel
import com.example.jchat.core.navigation.JChatApp
import com.example.jchat.ui.theme.JChatTheme
import java.util.UUID

data class PendingCallAction(
    val callId: String,
    val action: String
)

class MainActivity : ComponentActivity() {
    var pendingCallAction by mutableStateOf<PendingCallAction?>(null)
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        captureCallAction(intent)
        enableEdgeToEdge()
        setContent {
            val state: AppViewModel = viewModel()
            val dark by state.darkTheme.collectAsState()
            val dynamic by state.dynamicColors.collectAsState()
            JChatTheme(darkTheme = dark ?: isSystemInDarkTheme(), dynamicColor = dynamic) { JChatApp(state) }
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        captureCallAction(intent)
    }

    fun consumeCallAction(action: PendingCallAction) {
        if (pendingCallAction == action) pendingCallAction = null
    }

    private fun captureCallAction(intent: android.content.Intent?) {
        val callId = intent?.getStringExtra(CallNotificationPublisher.EXTRA_CALL_ID)
            ?: return
        val action = intent.getStringExtra(CallNotificationPublisher.EXTRA_CALL_ACTION)
            ?: return
        if (action !in setOf(
                CallNotificationPublisher.ACTION_ANSWER,
                CallNotificationPublisher.ACTION_DECLINE
            )
        ) return
        val normalizedCallId = try {
            UUID.fromString(callId).toString()
        } catch (_: IllegalArgumentException) {
            return
        }
        pendingCallAction = PendingCallAction(normalizedCallId, action)
    }
}
