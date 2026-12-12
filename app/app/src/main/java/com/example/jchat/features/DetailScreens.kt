package com.example.jchat.features

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.jchat.core.ui.ContactAvatar
import com.example.jchat.core.ui.MaterialSymbol
import com.example.jchat.data.mock.MockData

@Composable
fun DetailScreen(route: String, onBack: () -> Unit, onThemeChange: (Boolean?) -> Unit, dark: Boolean, systemTheme: Boolean = false, dynamicColors: Boolean = false, onDynamicColorsChange: (Boolean) -> Unit = {}) {
    val title = when {
        route.startsWith("contact:") -> "Información del contacto"
        route.startsWith("group:") -> "Información del grupo"
        route == "profile" -> "Mi perfil"
        route == "privacy" -> "Privacidad y seguridad"
        route == "notifications" -> "Notificaciones"
        route == "appearance" -> "Apariencia"
        else -> "Acerca de JChat"
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            MaterialSymbol(
                "arrow_back",
                Modifier.clickable(onClick = onBack).padding(horizontal = 12.dp),
                color = MaterialTheme.colorScheme.primary
            )
            Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        }
        when {
            route == "appearance" -> {
                Text("Tema de la aplicación", Modifier.padding(start = 22.dp, top = 22.dp, bottom = 8.dp), style = MaterialTheme.typography.titleMedium)
                listOf("Claro", "Oscuro", "Sistema").forEachIndexed { index, label ->
                    val selected = when (index) { 0 -> !dark && !systemTheme; 1 -> dark && !systemTheme; else -> systemTheme }
                    Row(Modifier.fillMaxWidth().clickable { onThemeChange(when (index) { 0 -> false; 1 -> true; else -> null }) }.padding(horizontal = 22.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = selected, onClick = { onThemeChange(when (index) { 0 -> false; 1 -> true; else -> null }) }); Text(label, Modifier.padding(start = 10.dp))
                    }
                }
                Text("Los colores dinámicos se pueden activar para adaptar JChat a tu dispositivo.", Modifier.padding(22.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                Row(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) { Text("Colores dinámicos", style = MaterialTheme.typography.titleSmall); Text("Usar la paleta del dispositivo (Android 12+)", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    Switch(dynamicColors, onDynamicColorsChange)
                }
            }
            route == "privacy" -> {
                listOf("Última conexión", "Foto de perfil", "Estado", "Confirmaciones de lectura", "Bloqueos").forEachIndexed { index, item -> PreferenceRow(item, listOf("Mis contactos", "Todos", "Mis contactos", "Activadas", "Ninguno")[index], index < 4) }
                PreferenceRow("Bloqueo con código", "Desactivado", true)
            }
            route == "notifications" -> {
                PreferenceRow("Notificaciones de mensajes", "Activadas", true)
                PreferenceRow("Sonido", "JChat · Suave", true)
                PreferenceRow("Vibración", "Predeterminada", true)
                PreferenceRow("Notificaciones de grupos", "Activadas", true)
                PreferenceRow("Vista previa", "Mostrar contenido", true)
            }
            route == "profile" -> {
                Column(Modifier.fillMaxWidth().padding(top = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    ContactAvatar("CT", 0xFFD1F2E8, size = 108)
                    Text("Cambiar foto", Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.primary)
                }
                PreferenceRow("Nombre", "Camila Torres", false)
                PreferenceRow("Nombre de usuario", "@cami.torres", false)
                PreferenceRow("Acerca de mí", "Diseñando cosas bonitas ✨", false)
                PreferenceRow("Teléfono", "+51 987 654 321", false)
            }
            route.startsWith("contact:") || route.startsWith("group:") -> {
                val group = route.startsWith("group:")
                val personId = route.substringAfter(':')
                val contact = MockData.contacts.find { it.id == personId } ?: MockData.contacts.first()
                Column(Modifier.fillMaxWidth().padding(vertical = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    ContactAvatar(if (group) "ED" else contact.initials, if (group) 0xFFD8E3F4 else contact.color, size = 100)
                    Text(if (group) "Equipo de diseño" else contact.name, Modifier.padding(top = 12.dp), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Text(if (group) "8 integrantes · Grupo" else if (contact.online) "en línea" else contact.status, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                PreferenceRow(if (group) "Descripción" else "Acerca de", if (group) "Ideas que toman forma juntas." else "Disponible para conversar", false)
                if (group) PreferenceRow("Participantes", "8 integrantes", false) else PreferenceRow("Archivos y enlaces", "12 elementos", false)
                PreferenceRow("Silenciar notificaciones", "Desactivado", true)
                PreferenceRow("Fondo de pantalla", "Predeterminado", false)
            }
            else -> Column(Modifier.fillMaxWidth().padding(top = 90.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                ContactAvatar("J", 0xFFCDEBE2, size = 84)
                Text("JChat", Modifier.padding(top = 16.dp), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text("Mensajería sencilla, conversaciones que importan.", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("Versión 1.0.0 · Interfaz de demostración", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun PreferenceRow(title: String, subtitle: String, toggle: Boolean) {
    var checked by remember { mutableStateOf(subtitle == "Activadas" || subtitle == "Activadas" || subtitle == "Desactivado" && title == "Silenciar notificaciones") }
    Row(Modifier.fillMaxWidth().clickable { if (toggle) checked = !checked }.padding(horizontal = 22.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { Text(title, style = MaterialTheme.typography.titleSmall); Text(if (toggle && (title.contains("Confirmaciones") || title.contains("bloqueo", true) || title.contains("Silenciar"))) if (checked) "Activado" else "Desactivado" else subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        if (toggle) {
            Switch(checked, { checked = it })
        } else {
            MaterialSymbol("chevron_right", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    HorizontalDivider(Modifier.padding(start = 22.dp, end = 22.dp), color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .65f))
}

@Composable
fun CallScreen(route: String, onBack: () -> Unit) {
    val video = route.startsWith("video:")
    val name = route.substringAfter(':', "Maya Torres")
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.SpaceBetween) {
        MaterialSymbol(
            "arrow_back",
            Modifier.align(Alignment.Start).clickable(onClick = onBack).padding(20.dp),
            color = MaterialTheme.colorScheme.primary
        )
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            ContactAvatar("${name.split(' ').firstOrNull()?.take(1) ?: "J"}${name.split(' ').getOrNull(1)?.take(1) ?: ""}", 0xFFD1F2E8, size = if (video) 148 else 128)
            Text(name, Modifier.padding(top = 20.dp), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text(if (video) "Videollamada · conectando…" else "Llamada de voz · 00:24", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Row(Modifier.fillMaxWidth().padding(bottom = 54.dp), horizontalArrangement = Arrangement.Center) {
            listOf("mic", "videocam", "call_end").forEachIndexed { index, icon ->
                FilledTonalButton(
                    onClick = { if (index == 2) onBack() },
                    modifier = Modifier.padding(horizontal = 9.dp).size(62.dp),
                    contentPadding = PaddingValues(0.dp),
                    colors = if (index == 2) ButtonDefaults.filledTonalButtonColors(
                        containerColor = MaterialTheme.colorScheme.error
                    ) else ButtonDefaults.filledTonalButtonColors()
                ) {
                    MaterialSymbol(
                        icon,
                        color = if (index == 2) MaterialTheme.colorScheme.onError
                        else MaterialTheme.colorScheme.onSecondaryContainer,
                        size = 22.sp
                    )
                }
            }
        }
    }
}
