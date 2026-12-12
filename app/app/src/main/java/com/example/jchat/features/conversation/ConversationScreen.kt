package com.example.jchat.features.conversation

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.jchat.core.navigation.AppViewModel
import com.example.jchat.core.ui.ContactAvatar
import com.example.jchat.core.ui.MaterialSymbol
import com.example.jchat.data.mock.*
import kotlinx.coroutines.launch

@Composable
fun ConversationScreen(id: String, viewModel: AppViewModel, onBack: () -> Unit, onOpen: (String) -> Unit) {
    val person = MockData.contacts.find { it.id == id } ?: MockData.contacts.first()
    val messages by viewModel.messages.collectAsState()
    var draft by remember { mutableStateOf("") }
    var recording by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    LaunchedEffect(messages.size) { if (messages.isNotEmpty()) listState.animateScrollToItem(messages.lastIndex) }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            MaterialSymbol(
                "arrow_back",
                Modifier.clickable(onClick = onBack).padding(horizontal = 10.dp),
                color = MaterialTheme.colorScheme.primary
            )
            ContactAvatar(person.initials, person.color, size = 42, online = person.online)
            Column(Modifier.weight(1f).clickable { onOpen("contact:${person.id}") }.padding(start = 10.dp)) {
                Text(person.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(if (person.online) "en línea" else "visto recientemente", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            }
            MaterialSymbol(
                "call",
                Modifier.clickable { onOpen("call:${person.name}") }.padding(10.dp),
                color = MaterialTheme.colorScheme.primary
            )
            MaterialSymbol(
                "videocam",
                Modifier.clickable { onOpen("video:${person.name}") }.padding(10.dp),
                color = MaterialTheme.colorScheme.primary
            )
            var menu by remember { mutableStateOf(false) }
            Box {
                MaterialSymbol(
                    "more_vert",
                    Modifier.clickable { menu = true }.padding(8.dp)
                )
                DropdownMenu(menu, { menu = false }) {
                    listOf("Ver contacto", "Buscar", "Silenciar", "Vaciar chat").forEach {
                        DropdownMenuItem(
                            text = { Text(it) },
                            onClick = {
                                menu = false
                                if (it == "Ver contacto") onOpen("contact:${person.id}")
                            }
                        )
                    }
                }
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState, contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item { DateSeparator("HOY") }
            items(messages, key = { it.id }) { message -> MessageBubble(message) }
            item { TypingIndicator(person.name) }
        }
        if (recording) Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.errorContainer).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            MaterialSymbol("fiber_manual_record", size = 18.sp, color = MaterialTheme.colorScheme.error)
            Text("  Grabando audio…", Modifier.weight(1f), color = MaterialTheme.colorScheme.onErrorContainer)
            Text("Cancelar", Modifier.clickable { recording = false })
        }
        Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.Bottom) {
            MaterialSymbol(
                "add",
                Modifier.clickable { draft = if (draft.isEmpty()) "📎 Archivo adjunto" else draft }.padding(10.dp),
                color = MaterialTheme.colorScheme.primary
            )
            Row(Modifier.weight(1f).background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(24.dp)).padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                MaterialSymbol(
                    "mood",
                    Modifier.clickable { draft += "😊" }.padding(end = 8.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Box(Modifier.weight(1f)) {
                    if (draft.isEmpty()) Text("Escribe un mensaje…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    BasicTextField(draft, { draft = it }, modifier = Modifier.fillMaxWidth(), maxLines = 5, textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface))
                }
                MaterialSymbol(
                    "photo_camera",
                    Modifier.clickable { draft = "📷 Foto" }.padding(start = 8.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.width(7.dp))
            if (draft.isNotBlank()) {
                Button(onClick = { viewModel.send(draft); draft = ""; scope.launch { listState.animateScrollToItem(messages.size) } }, contentPadding = PaddingValues(0.dp), modifier = Modifier.size(46.dp)) {
                    MaterialSymbol("send", color = MaterialTheme.colorScheme.onPrimary, size = 20.sp)
                }
            } else {
                FilledIconButton(onClick = { recording = !recording }, modifier = Modifier.size(46.dp)) {
                    MaterialSymbol(
                        if (recording) "stop" else "mic",
                        color = MaterialTheme.colorScheme.onPrimary,
                        size = 20.sp
                    )
                }
            }
        }
    }
}

@Composable
private fun DateSeparator(label: String) {
    Box(Modifier.fillMaxWidth().padding(vertical = 12.dp), contentAlignment = Alignment.Center) { Text(label, Modifier.background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(20.dp)).padding(horizontal = 14.dp, vertical = 6.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
}

@Composable
private fun MessageBubble(message: ChatMessage) {
    AnimatedVisibility(true, enter = fadeIn() + slideInVertically { it / 4 }) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = if (message.mine) Arrangement.End else Arrangement.Start) {
            Column(Modifier.widthIn(max = 310.dp).background(if (message.mine) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomEnd = if (message.mine) 5.dp else 18.dp, bottomStart = if (message.mine) 18.dp else 5.dp)).padding(horizontal = 13.dp, vertical = 9.dp)) {
                message.reply?.let {
                    Row(
                        Modifier.padding(bottom = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        MaterialSymbol("reply", size = 14.sp, color = MaterialTheme.colorScheme.primary)
                        Text("  $it", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    }
                }
                if (message.kind == "image") {
                    Box(
                        Modifier.fillMaxWidth().height(142.dp).background(
                            MaterialTheme.colorScheme.surfaceContainerHigh,
                            RoundedCornerShape(12.dp)
                        ),
                        contentAlignment = Alignment.Center
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            MaterialSymbol("image", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("  Vista previa de imagen", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                Text(message.text, style = MaterialTheme.typography.bodyLarge)
                Row(Modifier.align(Alignment.End), verticalAlignment = Alignment.CenterVertically) {
                    Text(message.time, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (message.mine) {
                        MaterialSymbol(
                            "done_all",
                            Modifier.padding(start = 4.dp),
                            size = 14.sp,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TypingIndicator(name: String) {
    Row(Modifier.padding(start = 5.dp).background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(16.dp)).padding(horizontal = 12.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("•••", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.width(8.dp)); Text("$name está escribiendo", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
