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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.jchat.core.ui.MaterialSymbol
import com.example.jchat.data.realtime.RealtimeConnectionState
import com.example.jchat.data.realtime.RealtimePresenceStatus

enum class ServerConnectionState {
    CHECKING,
    CONNECTED,
    UNAVAILABLE
}

data class ServerIdentifiers(
    val serverId: String?,
    val userId: String?,
    val sessionId: String?,
    val identityConfigured: Boolean,
    val identityId: String?,
    val identityRef: String?,
    val deviceId: String?,
    val identityKeyId: String?
)

@Composable
fun ServerSettingsScreen(
    currentUrl: String,
    savedServers: List<String> = emptyList(),
    connectionState: ServerConnectionState,
    connectionMessage: String?,
    onConnect: (String) -> Unit,
    onBack: (() -> Unit)? = null,
    nextThemeIcon: String = "light_mode",
    onCycleTheme: () -> Unit = {},
    realtimeStatus: RealtimePresenceStatus = RealtimePresenceStatus.IDLE,
    identifiers: ServerIdentifiers? = null,
    identifiersLoading: Boolean = false,
    identifiersError: String? = null,
    onRefreshIdentifiers: (() -> Unit)? = null,
    onOpenIdentity: (() -> Unit)? = null
) {
    var address by remember(currentUrl) { mutableStateOf(currentUrl) }
    var diagnosticCopied by remember(currentUrl) { mutableStateOf(false) }
    val clipboardManager = LocalClipboardManager.current
    LaunchedEffect(diagnosticCopied) {
        if (diagnosticCopied) {
            delay(1_500)
            diagnosticCopied = false
        }
    }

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
            IconButton(
                onClick = {
                    clipboardManager.setText(
                        AnnotatedString(
                            buildConnectionDiagnosticText(
                                currentUrl = currentUrl,
                                connectionState = connectionState,
                                connectionMessage = connectionMessage,
                                realtimeStatus = realtimeStatus,
                                identifiers = identifiers,
                                identifiersLoading = identifiersLoading,
                                identifiersError = identifiersError
                            )
                        )
                    )
                    diagnosticCopied = true
                },
                modifier = Modifier.semantics {
                    contentDescription = if (diagnosticCopied) {
                        "Diagnóstico copiado"
                    } else {
                        "Copiar diagnóstico de conexión"
                    }
                }
            ) {
                MaterialSymbol(
                    if (diagnosticCopied) "check" else "content_copy",
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            IconButton(onClick = onCycleTheme) {
                MaterialSymbol(nextThemeIcon, color = MaterialTheme.colorScheme.onSurface)
            }
        }

        Spacer(Modifier.height(24.dp))
        ConnectionStatusCard(connectionState, connectionMessage)
        Spacer(Modifier.height(12.dp))
        RealtimeStatusCard(realtimeStatus)
        Spacer(Modifier.height(12.dp))
        ServerIdentifiersCard(
            identifiers = identifiers,
            loading = identifiersLoading,
            error = identifiersError,
            onRefresh = onRefreshIdentifiers,
            onOpenIdentity = onOpenIdentity
        )
        Spacer(Modifier.height(20.dp))
        OutlinedTextField(
            value = address,
            onValueChange = { address = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Dominio o dirección del servidor") },
            placeholder = { Text("chat.ejemplo.com:8080") },
            supportingText = {
                Text("Usa NGINX (puerto 8080 en local) para conectar API y Realtime; acepta http:// o https://. Al cambiar el dominio, la app conserva la sesión si el nuevo servidor la acepta.")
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
private fun RealtimeStatusCard(status: RealtimePresenceStatus) {
    val connected = status.state == RealtimeConnectionState.CONNECTED
    val checking = status.state == RealtimeConnectionState.CONNECTING
    val tint = when {
        connected -> MaterialTheme.colorScheme.tertiary
        checking -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.error
    }
    val title = when (status.state) {
        RealtimeConnectionState.IDLE -> "Rust / Realtime sin sesión"
        RealtimeConnectionState.CONNECTING -> "Conectando con Rust / Realtime"
        RealtimeConnectionState.CONNECTED -> "Rust / Realtime conectado"
        RealtimeConnectionState.UNAVAILABLE -> "Rust / Realtime no conectado"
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
                MaterialSymbol(
                    if (connected) "check_circle" else "error",
                    size = 24.sp,
                    color = tint
                )
            }
            Column {
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    status.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun ServerIdentifiersCard(
    identifiers: ServerIdentifiers?,
    loading: Boolean,
    error: String?,
    onRefresh: (() -> Unit)?,
    onOpenIdentity: (() -> Unit)?
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "Identificadores",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                if (onRefresh != null) {
                    TextButton(onClick = onRefresh, enabled = !loading) {
                        Text(if (loading) "Actualizando…" else "Actualizar")
                    }
                }
            }
            if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.height(20.dp),
                    strokeWidth = 2.dp
                )
            }
            if (error != null) {
                Text(
                    error,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            if (identifiers == null) {
                Text(
                    "Inicia sesión para consultar los identificadores de esta cuenta.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                IdentifierRow("server_id", identifiers.serverId ?: "No disponible")
                IdentifierRow("user_id", identifiers.userId ?: "No disponible")
                IdentifierRow("session_id", identifiers.sessionId ?: "No disponible")
                IdentifierRow(
                    "identity_ref · global",
                    identifiers.identityRef ?: if (identifiers.identityConfigured) {
                        "No devuelto por el servidor"
                    } else {
                        "Identidad no vinculada"
                    }
                )
                IdentifierRow(
                    "identity_id · local",
                    identifiers.identityId ?: if (identifiers.identityConfigured) {
                        "No devuelto por el servidor"
                    } else {
                        "Identidad no vinculada"
                    }
                )
                IdentifierRow(
                    "device_id · local",
                    identifiers.deviceId ?: "Sesión sin dispositivo vinculado"
                )
                IdentifierRow(
                    "identity_key_id · local",
                    identifiers.identityKeyId ?: if (identifiers.identityConfigured) {
                        "Clave no encontrada en este dispositivo"
                    } else {
                        "Identidad no vinculada"
                    }
                )
                IdentifierRow("device_ref · global", "No implementado")
                if (!identifiers.identityConfigured && onOpenIdentity != null) {
                    Text(
                        "Esta cuenta no tiene identidad global vinculada en este servidor.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                    TextButton(onClick = onOpenIdentity) {
                        Text("Configurar identidad")
                    }
                }
            }
        }
    }
}

internal fun buildConnectionDiagnosticText(
    currentUrl: String,
    connectionState: ServerConnectionState,
    connectionMessage: String?,
    realtimeStatus: RealtimePresenceStatus,
    identifiers: ServerIdentifiers?,
    identifiersLoading: Boolean,
    identifiersError: String?
): String = buildString {
    appendLine("captured_at_utc=${java.time.Instant.now()}")
    appendLine("server_origin=${redactDiagnostic(currentUrl)}")
    appendLine("quarkus_state=${connectionState.name}")
    appendLine("quarkus_message=${redactDiagnostic(connectionMessage.orEmpty())}")
    appendLine("realtime_state=${realtimeStatus.state.name}")
    appendLine("realtime_message=${redactDiagnostic(realtimeStatus.message)}")
    appendLine("realtime_diagnostic=${redactDiagnostic(realtimeStatus.diagnostic)}")
    appendLine("identifiers_loading=$identifiersLoading")
    appendLine("identifiers_error=${redactDiagnostic(identifiersError.orEmpty())}")
    appendLine("identifiers_loaded=${identifiers != null}")
    identifiers?.let {
        appendLine("server_id=${it.serverId.orEmpty()}")
        appendLine("user_id=${it.userId.orEmpty()}")
        appendLine("session_id=${it.sessionId.orEmpty()}")
        appendLine("identity_configured=${it.identityConfigured}")
        appendLine("identity_id=${it.identityId.orEmpty()}")
        appendLine("identity_id_present=${!it.identityId.isNullOrBlank()}")
        appendLine("identity_ref=${it.identityRef.orEmpty()}")
        appendLine("identity_ref_present=${!it.identityRef.isNullOrBlank()}")
        appendLine("device_id=${it.deviceId.orEmpty()}")
        appendLine("device_id_present=${!it.deviceId.isNullOrBlank()}")
        appendLine("identity_key_id=${it.identityKeyId.orEmpty()}")
        appendLine("device_ref=not_implemented")
    }
}

internal fun redactDiagnostic(value: String): String = value
    .replace(
        Regex("(?i)(bearer\\s+)[A-Za-z0-9._~+/=-]+"),
        "$1<redacted>"
    )
    .replace(
        Regex("""(?i)("(?:accessToken|access_token|refreshToken|refresh_token|id_token|token|authorization|jwt|secret|password|api_key|client_secret|private_key)"\s*:\s*")[^"]*(")"""),
        "$1<redacted>$2"
    )
    .replace(
        Regex("""(?i)\b(access[_-]?token|refresh[_-]?token|id[_-]?token|token|authorization|jwt|secret|password|api[_-]?key|client[_-]?secret|private[_-]?key)\b(\s*[:=]\s*)(?:"[^"]*"|'[^']*'|[^\s&,;]+)"""),
        "$1$2<redacted>"
    )

@Composable
private fun IdentifierRow(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodySmall)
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
        connected -> "Quarkus / API conectado"
        else -> "Quarkus / API sin conexión"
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
