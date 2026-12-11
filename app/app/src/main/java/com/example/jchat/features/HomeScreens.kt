package com.example.jchat.features

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.jchat.core.ui.*
import com.example.jchat.data.mock.*

@Composable
fun ChatsScreen(onOpen: (String) -> Unit) {
    var search by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("Todos") }
    val visible = MockData.chats.filter { it.name.contains(search, true) || it.message.contains(search, true) }
        .filter { filter != "No leídos" || it.unread > 0 }
    Column(Modifier.fillMaxSize()) {
        ScreenTitle("JChat", "Tus conversaciones", trailing = {
            TextButton(onClick = { onOpen("profile") }) { Text("CT", fontWeight = FontWeight.Bold) }
        })
        SearchField(search, { search = it }, "Buscar en tus chats")
        Row(Modifier.padding(horizontal = 20.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Todos", "No leídos", "Grupos").forEach { item ->
                FilterChip(selected = filter == item, onClick = { filter = item }, label = { Text(item) })
            }
        }
        LazyColumn(contentPadding = PaddingValues(bottom = 20.dp)) {
            if (visible.any { it.pinned }) item { SectionLabel("Fijados") }
            items(visible.filter { it.pinned }, key = { it.id }) { chat -> ConversationItem(chat, onClick = { onOpen(if (chat.group) "group:${chat.id}" else "chat:${chat.id}") }) }
            if (visible.any { !it.pinned }) item { SectionLabel("Recientes") }
            items(visible.filter { !it.pinned }, key = { it.id }) { chat -> ConversationItem(chat, onClick = { onOpen(if (chat.group) "group:${chat.id}" else "chat:${chat.id}") }) }
            if (visible.isEmpty()) item { EmptyState("Sin conversaciones", "Prueba con otro nombre o mensaje.") }
        }
    }
}

@Composable
private fun ConversationItem(chat: ChatPreview, onClick: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    AnimatedVisibility(true, enter = fadeIn() + slideInVertically { it / 5 }) {
        Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
            ContactAvatar(chat.initials, chat.color, size = 54, online = chat.online)
            Column(Modifier.weight(1f).padding(start = 14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(chat.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = if (chat.unread > 0) FontWeight.Bold else FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(chat.time, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.height(5.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (chat.sentByMe) Text(if (chat.status == "read") "✓✓ " else "✓ ", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
                    Text(chat.message, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (chat.unread > 0) Box(Modifier.padding(start = 8.dp).size(22.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary), contentAlignment = Alignment.Center) { Text("${chat.unread}", color = MaterialTheme.colorScheme.onPrimary, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold) }
                    Box {
                        Text("⋮", Modifier.clickable { menu = true }.padding(start = 10.dp), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        DropdownMenu(menu, { menu = false }) { listOf("Marcar como leído", "Silenciar", "Archivar").forEach { DropdownMenuItem(text = { Text(it) }, onClick = { menu = false }) } }
                    }
                }
            }
        }
        HorizontalDivider(Modifier.padding(start = 88.dp, end = 20.dp), color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .65f))
    }
}

@Composable
fun ContactsScreen(onOpenChat: (String) -> Unit) {
    var search by remember { mutableStateOf("") }
    val people = MockData.contacts.filter { it.name.contains(search, true) }.sortedBy { it.name }
    Column(Modifier.fillMaxSize()) {
        ScreenTitle("Contactos", "Encuentra a tu gente", trailing = { Text("＋", style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.primary) })
        SearchField(search, { search = it }, "Buscar contactos")
        LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
            item { SectionLabel("Disponibles") }
            items(people.filter { it.online }, key = { it.id }) { ContactRow(it) { onOpenChat("chat:${it.id}") } }
            item { SectionLabel("Todos los contactos") }
            items(people.filter { !it.online }, key = { it.id }) { ContactRow(it) { onOpenChat("chat:${it.id}") } }
        }
    }
}

@Composable
private fun ContactRow(person: Contact, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 22.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        ContactAvatar(person.initials, person.color, size = 48, online = person.online)
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            Text(person.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(person.status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text("✉", Modifier.clip(CircleShape).clickable(onClick = onClick).padding(12.dp), color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
fun CallsScreen(onCall: (String) -> Unit) {
    Column(Modifier.fillMaxSize()) {
        ScreenTitle("Llamadas", "Siempre cerca, estés donde estés", trailing = { Text("＋", style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.primary) })
        LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
            item { SectionLabel("Hoy") }
            items(MockData.calls, key = { it.name + it.time }) { call ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    ContactAvatar(call.initials, MockData.contacts.find { it.name == call.name }?.color ?: 0xFFD1F2E8, size = 50)
                    Column(Modifier.weight(1f).padding(start = 14.dp)) {
                        Text(call.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = if (call.missed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                        Text((if (call.missed) "↙  " else if (call.detail.startsWith("Entrante")) "↙  " else "↗  ") + call.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Column(horizontalAlignment = Alignment.End) { Text(call.time, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant); Text(if (call.video) "▣" else "☎", Modifier.clickable { onCall("call:${call.name}") }.padding(8.dp), color = MaterialTheme.colorScheme.primary) }
                }
                HorizontalDivider(Modifier.padding(start = 86.dp, end = 22.dp), color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .7f))
            }
        }
    }
}

@Composable
fun SettingsScreen(onOpen: (String) -> Unit, dark: Boolean, onDarkChange: (Boolean) -> Unit) {
    Column(Modifier.fillMaxSize()) {
        ScreenTitle("Ajustes", "Tu espacio, a tu manera")
        Row(Modifier.fillMaxWidth().clickable { onOpen("profile") }.padding(horizontal = 22.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            ContactAvatar("CT", 0xFFD1F2E8, size = 62)
            Column(Modifier.weight(1f).padding(start = 14.dp)) { Text("Camila Torres", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold); Text("@cami.torres  ·  Ver perfil", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            Text("›", style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        SectionLabel("Preferencias")
        SettingRow("◐", "Apariencia", "Tema, colores y visualización") { onOpen("appearance") }
        SettingRow("◉", "Notificaciones", "Sonidos y alertas") { onOpen("notifications") }
        SettingRow("⌑", "Privacidad y seguridad", "Controla quién puede verte") { onOpen("privacy") }
        SectionLabel("Cuenta")
        SettingRow("◎", "Información personal", "Nombre, usuario y estado") { onOpen("profile") }
        SettingRow("ⓘ", "Acerca de JChat", "Versión 1.0.0 · Hecho para conectar") { onOpen("about") }
    }
}

@Composable
private fun SettingRow(icon: String, title: String, subtitle: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 22.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(icon, Modifier.width(38.dp), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary)
        Column(Modifier.weight(1f)) { Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold); Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        Text("›", style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
