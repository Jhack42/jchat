package com.example.jchat.features.conversation

import android.content.Intent
import android.net.Uri
import android.media.RingtoneManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.jchat.core.navigation.AppViewModel
import com.example.jchat.core.ui.MaterialSymbol
import com.example.jchat.data.local.ConversationSettings
import com.example.jchat.data.local.MessagePersistenceMode

@Composable
fun ConversationInfoScreen(
    id: String,
    viewModel: AppViewModel,
    serverOrigin: String,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val conversations by viewModel.conversations.collectAsState()
    val messages by viewModel.messages.collectAsState()
    val settingsError by viewModel.conversationSettingsError.collectAsState()
    val realtimeMessagePolicy by viewModel.realtimeMessagePolicy.collectAsState()
    val conversation = conversations.firstOrNull { it.id == id }
    val ringtonePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            val sound = result.data?.pickedRingtoneUri()?.toString()
            conversation?.let {
                viewModel.updateConversationSettings(
                    context,
                    serverOrigin,
                    id,
                    it.settings().copy(notificationSoundUri = sound)
                )
            }
        }
    }

    LaunchedEffect(id) {
        viewModel.loadMessages(id)
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            MaterialSymbol(
                "arrow_back",
                Modifier.clickable(onClick = onBack).padding(horizontal = 12.dp),
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                conversation?.title ?: "Información del chat",
                style = MaterialTheme.typography.titleLarge
            )
        }

        if (conversation == null) {
            Text(
                "No se encontró esta conversación en el almacenamiento local.",
                Modifier.padding(22.dp),
                color = MaterialTheme.colorScheme.error
            )
            return
        }

        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                start = 22.dp,
                end = 22.dp,
                bottom = 24.dp
            )
        ) {
            item {
                Text("Cifrado", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Cifrado de extremo a extremo")
                        Text(
                            if (conversation.e2eeEnabled) {
                                "El estado guardado no garantiza cifrado: MLS aún no está integrado."
                            } else {
                                "Desactivado. Los mensajes nuevos no tienen E2EE."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = conversation.e2eeEnabled,
                        onCheckedChange = {},
                        enabled = false
                    )
                }
                Text(
                    "Sin E2EE, el contenido puede ser leído por los servidores que lo transporten. "
                            + "El transporte TLS/WSS y el almacenamiento local SQLCipher son capas "
                            + "distintas y no sustituyen el cifrado de extremo a extremo.",
                    Modifier.padding(top = 8.dp, bottom = 20.dp),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall
                )

                Text("Persistencia de mensajes pendientes", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Elige qué ocurre cuando el destinatario está desconectado.",
                    Modifier.padding(top = 4.dp, bottom = 8.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall
                )
                PersistenceOption(
                    title = "Sin persistencia",
                    description = "Los mensajes permanecen únicamente en el dispositivo emisor.",
                    selected = realtimeMessagePolicy?.mode == "NONE",
                    enabled = false
                ) {}
                PersistenceOption(
                    title = "Persistencia temporal (RAM)",
                    description = "Rust conserva los mensajes mientras el proceso permanezca activo.",
                    selected = realtimeMessagePolicy?.mode == "RAM",
                    enabled = false
                ) {}
                PersistenceOption(
                    title = "Persistencia duradera (PostgreSQL)",
                    description = "Recomendada para emergencias. Los mensajes sobreviven reinicios y esperan al destinatario.",
                    selected = false,
                    enabled = false
                ) {}
                Text(
                    realtimeMessagePolicy?.let { policy ->
                        "Política efectiva del servidor: ${policy.mode}. " +
                            if (policy.mode == "RAM") {
                                "TTL ${policy.messageTtlSeconds}s; máximo " +
                                    "${policy.maxMessagesPerRecipient} mensajes y " +
                                    "${policy.maxBytesPerRecipient} bytes por destinatario; " +
                                    "${policy.maxBytesGlobal} bytes globales."
                            } else {
                                "Rust no conserva mensajes pendientes."
                            }
                    } ?: "No se pudo consultar la política efectiva del servidor.",
                    Modifier.padding(top = 8.dp, bottom = 20.dp),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall
                )

                Text("Notificaciones de este chat", style = MaterialTheme.typography.titleMedium)
                PreferenceSwitch(
                    title = "Permitir notificaciones",
                    checked = conversation.notificationsEnabled
                ) { enabled ->
                    viewModel.updateConversationSettings(
                        context,
                        serverOrigin,
                        id,
                        conversation.settings().copy(notificationsEnabled = enabled)
                    )
                }
                PreferenceSwitch(
                    title = "Vibración",
                    checked = conversation.vibrationEnabled,
                    enabled = conversation.notificationsEnabled
                ) { enabled ->
                    viewModel.updateConversationSettings(
                        context,
                        serverOrigin,
                        id,
                        conversation.settings().copy(vibrationEnabled = enabled)
                    )
                }
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Sonido")
                        Text(
                            if (conversation.notificationSoundUri == null) "Predeterminado"
                            else "Personalizado",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    TextButton(
                        enabled = conversation.notificationsEnabled,
                        onClick = {
                            val intent = Intent(RingtoneManager.ACTION_RINGTONE_PICKER).apply {
                                putExtra(
                                    RingtoneManager.EXTRA_RINGTONE_TYPE,
                                    RingtoneManager.TYPE_NOTIFICATION
                                )
                                putExtra(
                                    RingtoneManager.EXTRA_RINGTONE_EXISTING_URI,
                                    conversation.notificationSoundUri?.let(Uri::parse)
                                )
                                putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
                                putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
                            }
                            ringtonePicker.launch(intent)
                        }
                    ) {
                        Text("Elegir")
                    }
                }
                Text(
                    "Las preferencias se guardan en este dispositivo. Las notificaciones "
                            + "de mensajes aún no están conectadas a Realtime.",
                    Modifier.padding(bottom = 20.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall
                )
                settingsError?.let { error ->
                    Text(
                        error,
                        Modifier.padding(bottom = 16.dp),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }

                Text("Fotos y videos", style = MaterialTheme.typography.titleMedium)
                Text(
                    "El envío y la recepción de archivos multimedia aún no están implementados.",
                    Modifier.padding(vertical = 8.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall
                )
                Spacer(Modifier.height(12.dp))
                Text("Documentos y archivos", style = MaterialTheme.typography.titleMedium)
                Text(
                    "No hay soporte de archivos compartidos conectado.",
                    Modifier.padding(vertical = 8.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall
                )
                Spacer(Modifier.height(12.dp))
                Text("Enlaces", style = MaterialTheme.typography.titleMedium)
            }
            val links = messages.flatMap { message ->
                URL_PATTERN.findAll(message.plaintext).map { it.value.trimEnd('.', ',', ')', ']') }.toList()
            }.distinct()
            if (links.isEmpty()) {
                item {
                    Text(
                        "No hay enlaces en los mensajes locales.",
                        Modifier.padding(vertical = 8.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            } else {
                items(links) { link ->
                    Text(
                        link,
                        Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }
    }
}

@Composable
private fun PreferenceSwitch(
    title: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, Modifier.weight(1f))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled
        )
    }
}

@Composable
private fun PersistenceOption(
    title: String,
    description: String,
    selected: Boolean,
    enabled: Boolean = true,
    onSelected: () -> Unit
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onSelected)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = onSelected, enabled = enabled)
        Column(Modifier.padding(start = 8.dp)) {
            Text(title)
            Text(
                description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private fun com.example.jchat.data.local.LocalConversation.settings() = ConversationSettings(
    e2eeEnabled = e2eeEnabled,
    notificationsEnabled = notificationsEnabled,
    notificationSoundUri = notificationSoundUri,
    vibrationEnabled = vibrationEnabled,
    persistenceMode = persistenceMode
)

private val URL_PATTERN = Regex("https?://[^\\s]+", RegexOption.IGNORE_CASE)

private fun Intent.pickedRingtoneUri(): Uri? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java)
    } else {
        @Suppress("DEPRECATION")
        getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
    }
