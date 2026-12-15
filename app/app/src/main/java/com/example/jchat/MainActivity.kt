package com.example.jchat

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.jchat.core.navigation.AppViewModel
import com.example.jchat.core.navigation.JChatApp
import com.example.jchat.ui.theme.JChatTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
    }
}
