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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.jchat.core.navigation.AppViewModel
import com.example.jchat.core.ui.MaterialSymbol
import com.example.jchat.data.local.AudioTransferMode
import com.example.jchat.data.local.CallAccessRule
import com.example.jchat.data.local.ConversationSettings
import com.example.jchat.data.local.MessagePersistenceMode
import com.example.jchat.data.local.VideoCompressionMode
import com.example.jchat.data.media.LocalProfilePhotoStore
import com.example.jchat.features.CachedProfileAvatar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun ConversationInfoScreen(
    id: String,
    viewModel: AppViewModel,
    serverOrigin: String,
    onBack: () -> Unit,
    onOpenMedia: () -> Unit,
    onOpenStorage: () -> Unit,
    profilePhotoStore: LocalProfilePhotoStore? = null,
    profilePhotoRefreshKey: Int = 0
) {
    val context = LocalContext.current
    val conversations by viewModel.conversations.collectAsState()
    val messages by viewModel.messages.collectAsState()
    val settingsError by viewModel.conversationSettingsError.collectAsState()
    val realtimeMessagePolicy by viewModel.realtimeMessagePolicy.collectAsState()
    val conversation = conversations.firstOrNull { it.id == id }
    var menuExpanded by remember(id) { mutableStateOf(false) }
    var callAccessRule by remember(id) { mutableStateOf<CallAccessRule?>(null) }
    var callRuleLoaded by remember(id) { mutableStateOf(false) }
    var callRuleBusy by remember(id) { mutableStateOf(false) }
    var callRuleError by remember(id) { mutableStateOf<String?>(null) }
    var contactNameDialog by remember(id) { mutableStateOf(false) }
    var contactNameDraft by remember(id) { mutableStateOf("") }
    var contactNameSaving by remember(id) { mutableStateOf(false) }
    var contactNameError by remember(id) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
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

    LaunchedEffect(id, conversation?.peerIdentityId, conversation?.group) {
        viewModel.loadMessages(id)
        viewModel.loadFileTransfers(id)
        if (conversation?.group == false && !conversation.peerIdentityId.isNullOrBlank()) {
            try {
                callAccessRule = viewModel.callAccessRuleForConversation(id)
                callRuleError = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (exception: Exception) {
                callRuleError = exception.message ?: "No se pudo consultar la regla local."
            } finally {
                callRuleLoaded = true
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                MaterialSymbol("arrow_back", color = MaterialTheme.colorScheme.primary)
            }
            Text(
                conversation?.title ?: "Información del chat",
                Modifier.weight(1f),
                style = MaterialTheme.typography.titleLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            androidx.compose.foundation.layout.Box {
                IconButton(onClick = { menuExpanded = true }) {
                    MaterialSymbol("more_vert", color = MaterialTheme.colorScheme.primary)
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false }
                ) {
                    DropdownMenuItem(
                        text = { Text("Archivos multimedia, enlaces y documentos") },
                        onClick = {
                            menuExpanded = false
                            onOpenMedia()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Administrar almacenamiento") },
                        onClick = {
                            menuExpanded = false
                            onOpenStorage()
                        }
                    )
                }
            }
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
                Column(
                    Modifier.fillMaxWidth().padding(top = 18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    CachedProfileAvatar(
                        serverOrigin = serverOrigin,
                        remoteUserId = if (conversation.group) null else conversation.remoteUserId,
                        displayName = conversation.title,
                        photoStore = profilePhotoStore,
                        refreshKey = profilePhotoRefreshKey,
                        size = 104
                    )
                    Text(
                        conversation.title,
                        Modifier.padding(top = 14.dp),
                        style = MaterialTheme.typography.headlineSmall
                    )
                    conversation.peerEmail?.takeIf(String::isNotBlank)?.let { email ->
                        Text(
                            email,
                            Modifier.padding(top = 4.dp),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (
                        !conversation.group &&
                        conversation.localContactName != null &&
                        !conversation.peerUsername.isNullOrBlank()
                    ) {
                        Text(
                            "Nombre público: ~ ${conversation.peerUsername}",
                            Modifier.padding(top = 4.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text(
                        if (conversation.group) "Grupo" else "Chat",
                        Modifier.padding(top = 4.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (!conversation.group && !conversation.remoteUserId.isNullOrBlank()) {
                        TextButton(
                            onClick = {
                                contactNameDraft = conversation.localContactName
                                    ?: conversation.peerUsername?.takeIf(String::isNotBlank)
                                    ?: conversation.title.removePrefix("~ ").trim()
                                contactNameError = null
                                contactNameDialog = true
                            }
                        ) {
                            MaterialSymbol(
                                if (conversation.localContactName == null) "person_add" else "edit",
                                size = 18.sp,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                if (conversation.localContactName == null) {
                                    "  Guardar contacto"
                                } else {
                                    "  Editar nombre guardado"
                                }
                            )
                        }
                        Text(
                            "El nombre guardado solo se verá en esta cuenta y dispositivo.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                ConversationMediaPreview(
                    messages = messages,
                    viewModel = viewModel,
                    onOpenMedia = onOpenMedia
                )
                ConversationStorageAction(
                    id = id,
                    messageIds = messages.map { it.id },
                    viewModel = viewModel,
                    onClick = onOpenStorage
                )
                if (!conversation.group && !conversation.peerIdentityId.isNullOrBlank()) {
                    Spacer(Modifier.height(20.dp))
                    Text("Permisos de llamadas", style = MaterialTheme.typography.titleMedium)
                    Text(
                        when {
                            !callRuleLoaded -> "Consultando la regla local…"
                            callAccessRule?.blocked == true -> "Esta identidad está bloqueada."
                            callAccessRule?.canCall == true -> "Esta identidad puede llamarte."
                            else -> "Esta identidad no tiene permiso para llamarte."
                        },
                        Modifier.padding(top = 4.dp, bottom = 8.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        "El bloqueo elimina cualquier autorización anterior. Desbloquear no " +
                            "concede permiso; autorízala por separado. Estas reglas solo se " +
                            "guardan en este dispositivo.",
                        Modifier.padding(bottom = 8.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (callAccessRule?.blocked == true) {
                            TextButton(
                                enabled = callRuleLoaded && !callRuleBusy,
                                onClick = {
                                    scope.launch {
                                        callRuleBusy = true
                                        callRuleError = null
                                        try {
                                            viewModel.unblockCallsForConversation(id)
                                            callAccessRule =
                                                viewModel.callAccessRuleForConversation(id)
                                        } catch (cancelled: CancellationException) {
                                            throw cancelled
                                        } catch (exception: Exception) {
                                            callRuleError = exception.message
                                                ?: "No se pudo desbloquear la identidad."
                                        } finally {
                                            callRuleBusy = false
                                        }
                                    }
                                }
                            ) { Text("Desbloquear") }
                        } else {
                            TextButton(
                                enabled = callRuleLoaded && !callRuleBusy,
                                onClick = {
                                    scope.launch {
                                        callRuleBusy = true
                                        callRuleError = null
                                        try {
                                            viewModel.blockCallsForConversation(id)
                                            callAccessRule =
                                                viewModel.callAccessRuleForConversation(id)
                                        } catch (cancelled: CancellationException) {
                                            throw cancelled
                                        } catch (exception: Exception) {
                                            callRuleError = exception.message
                                                ?: "No se pudo bloquear la identidad."
                                        } finally {
                                            callRuleBusy = false
                                        }
                                    }
                                }
                            ) { Text("Bloquear") }
                        }
                        if (callAccessRule?.canCall == true) {
                            TextButton(
                                enabled = callRuleLoaded && !callRuleBusy,
                                onClick = {
                                    scope.launch {
                                        callRuleBusy = true
                                        callRuleError = null
                                        try {
                                            viewModel.revokeCallPermissionForConversation(id)
                                            callAccessRule =
                                                viewModel.callAccessRuleForConversation(id)
                                        } catch (cancelled: CancellationException) {
                                            throw cancelled
                                        } catch (exception: Exception) {
                                            callRuleError = exception.message
                                                ?: "No se pudo retirar el permiso."
                                        } finally {
                                            callRuleBusy = false
                                        }
                                    }
                                }
                            ) { Text("Retirar permiso") }
                        } else if (callAccessRule?.blocked != true) {
                            TextButton(
                                enabled = callRuleLoaded && !callRuleBusy,
                                onClick = {
                                    scope.launch {
                                        callRuleBusy = true
                                        callRuleError = null
                                        try {
                                            viewModel.authorizeCallsForConversation(id)
                                            callAccessRule =
                                                viewModel.callAccessRuleForConversation(id)
                                        } catch (cancelled: CancellationException) {
                                            throw cancelled
                                        } catch (exception: Exception) {
                                            callRuleError = exception.message
                                                ?: "No se pudo autorizar la identidad."
                                        } finally {
                                            callRuleBusy = false
                                        }
                                    }
                                }
                            ) { Text("Autorizar") }
                        }
                    }
                    callRuleError?.let { error ->
                        Text(
                            error,
                            Modifier.padding(bottom = 12.dp),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
                Spacer(Modifier.height(24.dp))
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

                Text("Compresión de video al enviar", style = MaterialTheme.typography.titleMedium)
                Text(
                    "La compresión solo se aplica a videos y nunca modifica el original. " +
                        "Se genera un MP4 H.264 de hasta 720p con audio AAC. El archivo comprimido " +
                        "debe quedar más pequeño que el original para enviarse.",
                    Modifier.padding(top = 4.dp, bottom = 8.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall
                )
                PersistenceOption(
                    title = "Original",
                    description = "Enviar todos los archivos sin modificar.",
                    selected = conversation.videoCompressionMode == VideoCompressionMode.ORIGINAL
                ) {
                    viewModel.updateConversationSettings(
                        context, serverOrigin, id,
                        conversation.settings().copy(videoCompressionMode = VideoCompressionMode.ORIGINAL)
                    )
                }
                PersistenceOption(
                    title = "Comprimir antes de enviar",
                    description = "Videos: convertir a MP4 H.264/AAC hasta 720p; otros archivos se conservan.",
                    selected = conversation.videoCompressionMode == VideoCompressionMode.COMPRESS
                ) {
                    viewModel.updateConversationSettings(
                        context, serverOrigin, id,
                        conversation.settings().copy(videoCompressionMode = VideoCompressionMode.COMPRESS)
                    )
                }
                PersistenceOption(
                    title = "Preguntar cada vez",
                    description = "Para videos, elegir original o intentar compresión.",
                    selected = conversation.videoCompressionMode == VideoCompressionMode.ASK
                ) {
                    viewModel.updateConversationSettings(
                        context, serverOrigin, id,
                        conversation.settings().copy(videoCompressionMode = VideoCompressionMode.ASK)
                    )
                }
                Spacer(Modifier.height(20.dp))

                Text("Envío de MP3", style = MaterialTheme.typography.titleMedium)
                Text(
                    "ZIP conserva el MP3 original sin recodificar y normalmente no reduce mucho " +
                        "su tamaño. El archivo original del dispositivo no se modifica.",
                    Modifier.padding(top = 4.dp, bottom = 8.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall
                )
                PersistenceOption(
                    title = "Enviar MP3 original",
                    description = "Usa el archivo MP3 sin empaquetarlo.",
                    selected = conversation.audioTransferMode == AudioTransferMode.ORIGINAL
                ) {
                    viewModel.updateConversationSettings(
                        context, serverOrigin, id,
                        conversation.settings().copy(audioTransferMode = AudioTransferMode.ORIGINAL)
                    )
                }
                PersistenceOption(
                    title = "Empaquetar como ZIP",
                    description = "Incluye el MP3 original dentro de un ZIP; no recodifica el audio.",
                    selected = conversation.audioTransferMode == AudioTransferMode.ZIP
                ) {
                    viewModel.updateConversationSettings(
                        context, serverOrigin, id,
                        conversation.settings().copy(audioTransferMode = AudioTransferMode.ZIP)
                    )
                }
                PersistenceOption(
                    title = "Preguntar cada vez",
                    description = "Elegir entre enviar el MP3 original o empaquetarlo como ZIP.",
                    selected = conversation.audioTransferMode == AudioTransferMode.ASK
                ) {
                    viewModel.updateConversationSettings(
                        context, serverOrigin, id,
                        conversation.settings().copy(audioTransferMode = AudioTransferMode.ASK)
                    )
                }
                Spacer(Modifier.height(20.dp))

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

            }
        }
        if (contactNameDialog) {
            AlertDialog(
                onDismissRequest = {
                    if (!contactNameSaving) contactNameDialog = false
                },
                title = { Text("Guardar contacto") },
                text = {
                    Column {
                        Text(
                            "Escribe el nombre con el que quieres identificar a esta persona. " +
                                "Solo tú lo verás."
                        )
                        OutlinedTextField(
                            value = contactNameDraft,
                            onValueChange = { contactNameDraft = it },
                            modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                            label = { Text("Nombre") },
                            singleLine = true,
                            enabled = !contactNameSaving
                        )
                        contactNameError?.let { error ->
                            Text(
                                error,
                                Modifier.padding(top = 8.dp),
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                },
                confirmButton = {
                    TextButton(
                        enabled = !contactNameSaving && contactNameDraft.isNotBlank(),
                        onClick = {
                            scope.launch {
                                contactNameSaving = true
                                contactNameError = null
                                try {
                                    viewModel.saveLocalContactName(
                                        conversationId = id,
                                        serverOrigin = serverOrigin,
                                        localName = contactNameDraft.trim()
                                    )
                                    contactNameDialog = false
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (exception: Exception) {
                                    contactNameError = exception.message
                                        ?: "No se pudo guardar el nombre del contacto."
                                } finally {
                                    contactNameSaving = false
                                }
                            }
                        }
                    ) { Text("Guardar") }
                },
                dismissButton = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (conversation.localContactName != null) {
                            TextButton(
                                enabled = !contactNameSaving,
                                onClick = {
                                    scope.launch {
                                        contactNameSaving = true
                                        contactNameError = null
                                        try {
                                            viewModel.saveLocalContactName(
                                                conversationId = id,
                                                serverOrigin = serverOrigin,
                                                localName = null
                                            )
                                            contactNameDialog = false
                                        } catch (cancelled: CancellationException) {
                                            throw cancelled
                                        } catch (exception: Exception) {
                                            contactNameError = exception.message
                                                ?: "No se pudo restaurar el nombre público."
                                        } finally {
                                            contactNameSaving = false
                                        }
                                    }
                                }
                            ) { Text("Restablecer") }
                        }
                        TextButton(
                            enabled = !contactNameSaving,
                            onClick = { contactNameDialog = false }
                        ) { Text("Cancelar") }
                    }
                }
            )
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
    persistenceMode = persistenceMode,
    videoCompressionMode = videoCompressionMode,
    audioTransferMode = audioTransferMode
)

private fun Intent.pickedRingtoneUri(): Uri? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java)
    } else {
        @Suppress("DEPRECATION")
        getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
    }
