package com.example.jchat.features

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.jchat.core.ui.ContactAvatar
import com.example.jchat.core.ui.MaterialSymbol
import com.example.jchat.core.navigation.MessageDeletionDiagnostic
import com.example.jchat.data.auth.SavedAccount
import com.example.jchat.data.local.ProfileAvatarContact
import com.example.jchat.data.local.SqlCipherChatStore
import com.example.jchat.data.media.LocalProfileImageMetadata
import com.example.jchat.data.media.LocalProfilePhotoStore
import com.example.jchat.data.settings.DevelopmentModeSettings
import com.example.jchat.core.ui.SectionLabel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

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
fun DevelopmentModeScreen(
    settings: DevelopmentModeSettings,
    onSettingsChange: (DevelopmentModeSettings) -> Unit,
    onBack: () -> Unit,
    messageDeletionDiagnostics: List<MessageDeletionDiagnostic> = emptyList(),
    onClearMessageDeletionDiagnostics: () -> Unit = {}
) {
    var selectedDeletionDiagnostic by remember { mutableStateOf<MessageDeletionDiagnostic?>(null) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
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
                "Modo de desarrollo",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold
            )
        }
        Text(
            "Activa herramientas temporales para revisar el funcionamiento de JChat. "
                + "Solo aparecerán en las secciones que selecciones.",
            Modifier.padding(horizontal = 22.dp, vertical = 16.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium
        )
        DevelopmentSettingRow(
            title = "Activar modo de desarrollo",
            subtitle = "Muestra controles técnicos dentro de la aplicación.",
            checked = settings.enabled,
            onCheckedChange = {
                onSettingsChange(settings.copy(enabled = it))
            }
        )
        SectionLabel("Secciones")
        DevelopmentSettingRow(
            title = "Chats: copiar detalles del mensaje",
            subtitle = "Agrega un botón para copiar el diagnóstico de entrega.",
            checked = settings.showMessageCopy,
            enabled = settings.enabled,
            onCheckedChange = {
                onSettingsChange(settings.copy(showMessageCopy = it))
            }
        )
        DevelopmentSettingRow(
            title = "Chats: estado del cifrado",
            subtitle = "Muestra el modo de cifrado guardado para cada mensaje.",
            checked = settings.showEncryptionStatus,
            enabled = settings.enabled,
            onCheckedChange = {
                onSettingsChange(settings.copy(showEncryptionStatus = it))
            }
        )
        Text(
            "El modo E2EE aún no está integrado. Este indicador muestra el modo "
                + "registrado en el mensaje y no confirma que su contenido esté cifrado de extremo a extremo.",
            Modifier.padding(horizontal = 22.dp, vertical = 12.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall
        )
        SectionLabel("Diagnóstico: eliminar para todos")
        Text(
            "La confirmación se recibe del dispositivo destinatario. El estado del gateway solo indica " +
                "si pudo retransmitir la solicitud; no confirma que el otro dispositivo la aplicó.",
            Modifier.padding(horizontal = 22.dp, vertical = 8.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall
        )
        val latestDiagnostic = messageDeletionDiagnostics.firstOrNull()
        Button(
            onClick = { selectedDeletionDiagnostic = latestDiagnostic },
            enabled = latestDiagnostic != null,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 8.dp)
        ) {
            Text(
                latestDiagnostic?.let(::messageDeletionStatusLabel)
                    ?: "Esperando una confirmación de eliminación"
            )
        }
        if (messageDeletionDiagnostics.isEmpty()) {
            Text(
                "Todavía no hay solicitudes de eliminación para mostrar.",
                Modifier.padding(horizontal = 22.dp, vertical = 8.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall
            )
        } else {
            messageDeletionDiagnostics.forEach { diagnostic ->
                Card(
                    Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 5.dp)
                ) {
                    Column(Modifier.fillMaxWidth().padding(14.dp)) {
                        Text(
                            messageDeletionStatusLabel(diagnostic),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            diagnostic.detail,
                            Modifier.padding(top = 4.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall
                        )
                        Text(
                            "ID: ${diagnostic.messageId}",
                            Modifier.padding(top = 4.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.labelSmall
                        )
                        Text(
                            "Actualizado: ${
                                DateFormat.getDateTimeInstance().format(Date(diagnostic.updatedAt))
                            }",
                            Modifier.padding(top = 2.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                }
            }
            TextButton(
                onClick = {
                    onClearMessageDeletionDiagnostics()
                    selectedDeletionDiagnostic = null
                },
                modifier = Modifier.align(Alignment.End).padding(horizontal = 14.dp)
            ) {
                Text("Limpiar diagnóstico")
            }
        }
    }
    selectedDeletionDiagnostic?.let { diagnostic ->
        AlertDialog(
            onDismissRequest = { selectedDeletionDiagnostic = null },
            title = { Text(messageDeletionStatusLabel(diagnostic)) },
            text = {
                Text(
                    "${diagnostic.detail}\n\n" +
                        "ID del mensaje: ${diagnostic.messageId}\n" +
                        "Identidad destinataria: ${diagnostic.peerIdentityId ?: "desconocida"}"
                )
            },
            confirmButton = {
                TextButton(onClick = { selectedDeletionDiagnostic = null }) {
                    Text("Cerrar")
                }
            }
        )
    }
}

private fun messageDeletionStatusLabel(diagnostic: MessageDeletionDiagnostic): String =
    when (diagnostic.status) {
        "WAITING" -> "Esperando confirmación del otro dispositivo"
        "RELAYED" -> "Solicitud retransmitida; falta confirmación"
        "CONFIRMED" -> "Confirmación recibida: eliminado en el otro dispositivo"
        "CONFIRMATION_SENT" -> "Eliminado aquí; confirmación en curso"
        "OFFLINE" -> "El otro dispositivo no está conectado"
        else -> "Resultado de eliminación: ${diagnostic.status}"
    }

@Composable
private fun DevelopmentSettingRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        Modifier.fillMaxWidth()
            .clickable(enabled = enabled) { onCheckedChange(!checked) }
            .padding(horizontal = 22.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled
        )
    }
}

@Composable
fun MyProfileScreen(
    account: SavedAccount,
    chatStore: SqlCipherChatStore,
    onBack: () -> Unit,
    onLocalProfilePhotoChanged: (LocalProfileImageMetadata?, Boolean) -> Unit = { _, _ -> },
    onProfileSharingChanged: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val photoStore = remember(context, chatStore) { LocalProfilePhotoStore(context, chatStore) }
    var avatar by remember(account.id) { mutableStateOf<ImageBitmap?>(null) }
    var hasLocalPhoto by remember(account.id) { mutableStateOf(false) }
    var loading by remember(account.id) { mutableStateOf(true) }
    var savingPhoto by remember { mutableStateOf(false) }
    var errorMessage by remember(account.id) { mutableStateOf<String?>(null) }
    var ownerIdentityRef by remember(account.id) { mutableStateOf<String?>(null) }
    var sharingEnabled by remember(account.id) { mutableStateOf(false) }
    var profileContacts by remember(account.id) { mutableStateOf<List<ProfileAvatarContact>>(emptyList()) }
    val imagePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                savingPhoto = true
                errorMessage = null
                try {
                    val savedPhoto = withContext(Dispatchers.IO) {
                        photoStore.saveFromUri(
                            account.serverUrl,
                            account.userId,
                            context.contentResolver,
                            uri
                        )
                        photoStore.loadThumbnail(account.serverUrl, account.userId)?.asImageBitmap() to
                            photoStore.metadata(account.serverUrl, account.userId)
                    }
                    avatar = savedPhoto.first
                    hasLocalPhoto = true
                    onLocalProfilePhotoChanged(savedPhoto.second, false)
                } catch (exception: Exception) {
                    errorMessage = exception.message ?: "No se pudo actualizar la foto de perfil."
                } finally {
                    savingPhoto = false
                }
            }
        }
    }

    LaunchedEffect(account.id, account.serverUrl, account.userId) {
        loading = true
        errorMessage = null
        try {
            val localPhoto = withContext(Dispatchers.IO) {
                val exists = chatStore.profilePhotoPath(account.serverUrl, account.userId) != null
                Triple(
                    exists,
                    photoStore.loadThumbnail(account.serverUrl, account.userId)?.asImageBitmap(),
                    if (exists) photoStore.metadata(account.serverUrl, account.userId) else null
                )
            }
            hasLocalPhoto = localPhoto.first
            avatar = localPhoto.second
            localPhoto.third?.let { onLocalProfilePhotoChanged(it, true) }
            val settings = withContext(Dispatchers.IO) {
                val identityRef = chatStore.accountIdentityRef(account.serverUrl, account.userId)
                identityRef?.let {
                    Triple(
                        it,
                        chatStore.profileAvatarSharingEnabled(account.id, it),
                        chatStore.profileAvatarContacts(it)
                    )
                }
            }
            ownerIdentityRef = settings?.first
            sharingEnabled = settings?.second ?: false
            profileContacts = settings?.third.orEmpty()
        } catch (exception: Exception) {
            errorMessage = exception.message ?: "No se pudo cargar la foto local."
        } finally {
            loading = false
        }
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
            Text("Mi perfil", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        }

        if (loading) {
            CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally).padding(24.dp))
        } else {
            Column(
                Modifier.fillMaxWidth().padding(top = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if (avatar == null) {
                    ContactAvatar(
                        account.displayName.take(1).uppercase().ifBlank { "J" },
                        0xFFD1F2E8,
                        size = 112
                    )
                } else {
                    Image(
                        bitmap = avatar!!,
                        contentDescription = "Foto de perfil",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.size(112.dp).clip(androidx.compose.foundation.shape.CircleShape)
                    )
                }
                Spacer(Modifier.height(16.dp))
                Button(
                    onClick = {
                        imagePicker.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    },
                    enabled = !savingPhoto
                ) {
                    if (savingPhoto) {
                        CircularProgressIndicator(
                            Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(
                        if (savingPhoto) "Guardando foto…"
                        else if (hasLocalPhoto) "Cambiar foto"
                        else "Añadir foto"
                    )
                }
                if (hasLocalPhoto) {
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                savingPhoto = true
                                errorMessage = null
                                try {
                                    withContext(Dispatchers.IO) {
                                        photoStore.delete(account.serverUrl, account.userId)
                                    }
                                    avatar = null
                                    hasLocalPhoto = false
                                    onLocalProfilePhotoChanged(null, false)
                                } catch (exception: Exception) {
                                    errorMessage = exception.message ?: "No se pudo eliminar la foto."
                                } finally {
                                    savingPhoto = false
                                }
                            }
                        },
                        enabled = !savingPhoto,
                        modifier = Modifier.padding(top = 8.dp)
                    ) {
                        Text("Eliminar foto")
                    }
                }
                Text(
                    account.displayName,
                    Modifier.padding(top = 20.dp),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    "@${account.username}",
                    Modifier.padding(top = 4.dp),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    account.email,
                    Modifier.padding(top = 4.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    "La foto se guarda solo en este dispositivo.",
                    Modifier.padding(top = 12.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                HorizontalDivider(Modifier.padding(horizontal = 24.dp, vertical = 18.dp))
                Text(
                    "Sincronización de metadatos",
                    Modifier.fillMaxWidth().padding(horizontal = 24.dp),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    "No se transfiere ninguna imagen. El estado se comparte solo con los contactos que autorices.",
                    Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 6.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Compartir estado", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "TLS_ONLY para metadatos; E2EE próximamente, deshabilitado.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = sharingEnabled,
                        enabled = ownerIdentityRef != null,
                        onCheckedChange = { enabled ->
                            val ownerRef = ownerIdentityRef ?: return@Switch
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    chatStore.setProfileAvatarSharingEnabled(
                                        account.id,
                                        ownerRef,
                                        enabled
                                    )
                                }
                                sharingEnabled = enabled
                                onProfileSharingChanged()
                            }
                        }
                    )
                }
                profileContacts.forEach { contact ->
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(contact.displayName, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                contact.identityRef.takeLast(12),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = contact.allowed,
                            enabled = sharingEnabled,
                            onCheckedChange = { allowed ->
                                val ownerRef = ownerIdentityRef ?: return@Switch
                                scope.launch {
                                    withContext(Dispatchers.IO) {
                                        chatStore.setProfileAvatarContactAllowed(
                                            ownerRef,
                                            contact.identityRef,
                                            allowed
                                        )
                                    }
                                    profileContacts = profileContacts.map {
                                        if (it.identityRef == contact.identityRef) it.copy(allowed = allowed) else it
                                    }
                                    onProfileSharingChanged()
                                }
                            }
                        )
                    }
                }
                errorMessage?.let { error ->
                    Text(
                        error,
                        Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 16.dp),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        }
    }
}

@Composable
fun CallScreen(route: String, onBack: () -> Unit) {
    val videoCall = route.startsWith("video:")
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        MaterialSymbol(
            "arrow_back",
            Modifier.align(Alignment.Start).clickable(onClick = onBack).padding(20.dp),
            color = MaterialTheme.colorScheme.primary
        )
        MaterialSymbol(
            if (videoCall) "videocam" else "call",
            Modifier.padding(top = 48.dp),
            size = 48.sp,
            color = MaterialTheme.colorScheme.primary
        )
        Text(
            if (videoCall) "Las videollamadas aún no están disponibles."
            else "Las llamadas de voz aún no están disponibles.",
            Modifier.padding(horizontal = 24.dp, vertical = 20.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
