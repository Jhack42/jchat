package com.example.jchat.features

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.jchat.core.ui.ContactAvatar
import com.example.jchat.core.ui.MaterialSymbol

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
                Text(
                    "Los controles de privacidad aún no están conectados al servidor.",
                    Modifier.padding(22.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            route == "notifications" -> {
                Text(
                    "Las preferencias de notificaciones aún no están disponibles.",
                    Modifier.padding(22.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            route == "profile" -> {
                Column(Modifier.fillMaxWidth().padding(top = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    ContactAvatar("J", 0xFFD1F2E8, size = 108)
                }
                Text(
                    "El servidor aún no ha proporcionado información de perfil.",
                    Modifier.padding(22.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            route.startsWith("contact:") || route.startsWith("group:") -> {
                Text(
                    "No hay información sincronizada para este contacto o grupo.",
                    Modifier.padding(22.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            else -> Column(Modifier.fillMaxWidth().padding(top = 90.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                ContactAvatar("J", 0xFFCDEBE2, size = 84)
                Text("JChat", Modifier.padding(top = 16.dp), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text("Mensajería sencilla, conversaciones que importan.", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
fun CallScreen(route: String, onBack: () -> Unit) {
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        MaterialSymbol(
            "arrow_back",
            Modifier.align(Alignment.Start).clickable(onClick = onBack).padding(20.dp),
            color = MaterialTheme.colorScheme.primary
        )
        Text(
            "Las llamadas aún no están disponibles.",
            Modifier.padding(top = 40.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
