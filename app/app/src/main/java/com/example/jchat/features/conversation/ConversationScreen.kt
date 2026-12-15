package com.example.jchat.features.conversation

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.jchat.core.navigation.AppViewModel
import com.example.jchat.core.ui.MaterialSymbol
import com.example.jchat.data.local.LocalMessage
import com.example.jchat.data.local.MessageEncryptionMode
import java.text.DateFormat
import java.util.Date

@Composable
fun ConversationScreen(
    id: String,
    viewModel: AppViewModel,
    onBack: () -> Unit,
    onOpenInfo: () -> Unit
) {
    val messages by viewModel.messages.collectAsState()
    val conversations by viewModel.conversations.collectAsState()
    val title = conversations.firstOrNull { it.id == id }?.title ?: "Conversación"
    var draft by remember(id) { mutableStateOf("") }
    val listState = rememberLazyListState()
    LaunchedEffect(id) { viewModel.loadMessages(id) }
    LaunchedEffect(messages.size, id) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.lastIndex)
        viewModel.markVisibleMessagesRead(id)
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            MaterialSymbol(
                "arrow_back",
                Modifier.clickable(onClick = onBack).padding(horizontal = 10.dp),
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                title,
                Modifier.clickable(onClick = onOpenInfo).padding(vertical = 8.dp),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold
            )
        }
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            state = listState,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                horizontal = 14.dp,
                vertical = 12.dp
            )
        ) {
            items(messages, key = { it.id }) { message -> MessageRow(message) }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text("Escribe un mensaje…") },
                shape = RoundedCornerShape(24.dp),
                maxLines = 5
            )
            Spacer(Modifier.width(8.dp))
            FilledIconButton(
                onClick = {
                    viewModel.sendMessage(id, draft)
                    draft = ""
                },
                enabled = draft.isNotBlank()
            ) {
                MaterialSymbol("send")
            }
        }
    }
}

@Composable
private fun MessageRow(message: LocalMessage) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 14.dp),
        horizontalArrangement = if (message.isMine) Arrangement.End else Arrangement.Start
    ) {
        Column(
            Modifier.background(
                if (message.isMine) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.surfaceContainer,
                RoundedCornerShape(16.dp)
            ).padding(horizontal = 13.dp, vertical = 9.dp)
        ) {
            Text(message.plaintext, style = MaterialTheme.typography.bodyLarge)
            Text(
                when (message.encryptionMode) {
                    MessageEncryptionMode.E2EE -> "Cifrado de extremo a extremo"
                    MessageEncryptionMode.PLAINTEXT -> "Sin cifrado E2EE"
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(message.createdAt)),
                Modifier.align(Alignment.End),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (message.isMine) {
                Text(
                    when (message.deliveryState) {
                        "QUEUED" -> "◷"
                        "SENT" -> "✓"
                        "DELIVERED" -> "✓✓"
                        else -> "!"
                    },
                    Modifier.align(Alignment.End),
                    style = MaterialTheme.typography.labelSmall,
                    color = when (message.deliveryState) {
                        "DELIVERED" -> if (message.readAt != null)
                            MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }
        }
    }
}
