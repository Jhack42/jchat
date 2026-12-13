package com.example.jchat.features.auth

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.jchat.core.ui.MaterialSymbol

enum class ServerConnectionState {
    CHECKING,
    CONNECTED,
    UNAVAILABLE
}

@Composable
fun ServerSettingsScreen(
    currentUrl: String,
    savedServers: List<String> = emptyList(),
    connectionState: ServerConnectionState,
    connectionMessage: String?,
    onConnect: (String) -> Unit,
    onBack: (() -> Unit)? = null,
    nextThemeIcon: String = "light_mode",
    onCycleTheme: () -> Unit = {}
) {
    var address by remember(currentUrl) { mutableStateOf(currentUrl) }

    Column(
        Modifier.fillMaxSize()
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.Top
    ) {
        if (onBack != null) {
            TextButton(onClick = onBack) {
                MaterialSymbol("arrow_back", size = 20.sp, color = MaterialTheme.colorScheme.primary)
                Text("Volver", Modifier.padding(start = 8.dp))
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically
            ) {
                MaterialSymbol(
                    "dns",
                    size = 32.sp,
                    color = MaterialTheme.colorScheme.primary
                )
                Column(Modifier.padding(start = 12.dp)) {
                    Text("Servidor JChat", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Text(
                        "Conecta tu dispositivo a tu instancia",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            IconButton(onClick = onCycleTheme) {
                MaterialSymbol(nextThemeIcon, color = MaterialTheme.colorScheme.onSurface)
            }
        }

        Spacer(Modifier.height(24.dp))
        ConnectionStatusCard(connectionState, connectionMessage)
        Spacer(Modifier.height(20.dp))
        OutlinedTextField(
            value = address,
            onValueChange = { address = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Dominio o dirección del servidor") },
            placeholder = { Text("chat.ejemplo.com:9016") },
            supportingText = {
                Text("Acepta una URL con http:// o https://. Si no indicas protocolo, se detecta automáticamente.")
            },
            singleLine = true
        )
        if (connectionState == ServerConnectionState.CONNECTED
            && currentUrl.startsWith("http://", ignoreCase = true)
        ) {
            Row(
                Modifier.padding(top = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                MaterialSymbol("warning", size = 18.sp, color = MaterialTheme.colorScheme.error)
                Text(
                    "  HTTP no cifra el tráfico; usa HTTPS en redes públicas.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        Button(
            modifier = Modifier.fillMaxWidth(),
            enabled = connectionState != ServerConnectionState.CHECKING && address.isNotBlank(),
            onClick = { onConnect(address.trim()) }
        ) {
            if (connectionState == ServerConnectionState.CHECKING) {
                CircularProgressIndicator(
                    modifier = Modifier.height(18.dp),
                    color = MaterialTheme.colorScheme.onPrimary,
                    strokeWidth = 2.dp
                )
                Text("  Comprobando servidor…")
            } else {
                MaterialSymbol("sync", size = 20.sp, color = MaterialTheme.colorScheme.onPrimary)
                Text("  Conectar y continuar")
            }
        }
        val otherServers = savedServers.filterNot { it.equals(currentUrl, ignoreCase = true) }
        if (otherServers.isNotEmpty()) {
            Spacer(Modifier.height(24.dp))
            Text(
                "Tus otros servidores",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            otherServers.forEach { savedServer ->
                OutlinedButton(
                    modifier = Modifier.fillMaxWidth(),
                    enabled = connectionState != ServerConnectionState.CHECKING,
                    onClick = { onConnect(savedServer) }
                ) {
                    MaterialSymbol("dns", size = 20.sp)
                    Text("  $savedServer")
                }
            }
        }
    }
}

@Composable
private fun ConnectionStatusCard(state: ServerConnectionState, message: String?) {
    val connected = state == ServerConnectionState.CONNECTED
    val checking = state == ServerConnectionState.CHECKING
    val tint = when {
        checking -> MaterialTheme.colorScheme.primary
        connected -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.error
    }
    val icon = when {
        checking -> "sync"
        connected -> "check_circle"
        else -> "error"
    }
    val title = when {
        checking -> "Comprobando conexión"
        connected -> "Backend conectado"
        else -> "Sin conexión con el backend"
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = tint.copy(alpha = 0.1f))
    ) {
        Row(
            Modifier.fillMaxWidth().padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (checking) {
                CircularProgressIndicator(
                    modifier = Modifier.height(24.dp),
                    color = tint,
                    strokeWidth = 2.dp
                )
            } else {
                MaterialSymbol(icon, size = 24.sp, color = tint)
            }
            Column {
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    message ?: when (state) {
                        ServerConnectionState.CHECKING -> "Verificando el dominio y el protocolo."
                        ServerConnectionState.CONNECTED -> "La app ya puede comunicarse con JChat."
                        ServerConnectionState.UNAVAILABLE -> "Revisa la dirección y vuelve a intentarlo."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
