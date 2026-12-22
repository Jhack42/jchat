package com.example.jchat.features

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.jchat.core.ui.*
import com.example.jchat.core.navigation.AppViewModel
import com.example.jchat.data.auth.ContactSearchResult
import com.example.jchat.data.auth.JChatApi
import com.example.jchat.data.auth.JChatApiException
import com.example.jchat.data.auth.SavedAccount
import com.example.jchat.data.local.LocalConversation
import com.example.jchat.data.media.LocalProfilePhotoStore
import com.example.jchat.features.auth.buildSessionErrorDiagnostic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

@Composable
fun ChatsScreen(
    viewModel: AppViewModel,
    serverOrigin: String,
    accountUserId: String?,
    profilePhotoStore: LocalProfilePhotoStore?,
    profilePhotoRefreshKey: Int,
    onOpen: (String) -> Unit
) {
    var search by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("Todos") }
    var menuExpanded by remember { mutableStateOf(false) }
    val conversations by viewModel.conversations.collectAsState()
    val visible = conversations
        .filter { it.title.contains(search, true) || it.lastMessage.orEmpty().contains(search, true) }
        .filter { filter != "Grupos" || it.group }
    Column(Modifier.fillMaxSize()) {
        ScreenTitle("JChat", "Tus conversaciones", trailing = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { onOpen("accounts") }) {
                    CachedProfileAvatar(
                        serverOrigin = serverOrigin,
                        remoteUserId = accountUserId,
                        displayName = "Cuenta",
                        photoStore = profilePhotoStore,
                        refreshKey = profilePhotoRefreshKey,
                        size = 36
                    )
                }
                Box {
                    TextButton(onClick = { menuExpanded = true }) {
                        MaterialSymbol("more_vert")
                    }
                    DropdownMenu(menuExpanded, { menuExpanded = false }) {
                        DropdownMenuItem(
                            text = { Text("Dispositivos vinculados") },
                            onClick = {
                                menuExpanded = false
                                onOpen("linked-devices")
                            }
                        )
                    }
                }
            }
        })
        SearchField(search, { search = it }, "Buscar en tus chats")
        Row(Modifier.padding(horizontal = 20.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Todos", "Grupos").forEach { item ->
                FilterChip(selected = filter == item, onClick = { filter = item }, label = { Text(item) })
            }
        }
        LazyColumn(contentPadding = PaddingValues(bottom = 20.dp)) {
            items(visible, key = { it.id }) { conversation ->
                ConversationItem(
                    conversation = conversation,
                    serverOrigin = serverOrigin,
                    profilePhotoStore = profilePhotoStore,
                    profilePhotoRefreshKey = profilePhotoRefreshKey
                ) {
                    onOpen(if (conversation.group) "group:${conversation.id}" else "chat:${conversation.id}")
                }
            }
            if (visible.isEmpty()) item { EmptyState("Sin conversaciones", "Las conversaciones sincronizadas aparecerán aquí.") }
        }
    }
}

@Composable
private fun ConversationItem(
    conversation: LocalConversation,
    serverOrigin: String,
    profilePhotoStore: LocalProfilePhotoStore?,
    profilePhotoRefreshKey: Int,
    onClick: () -> Unit
) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        CachedProfileAvatar(
            serverOrigin = serverOrigin,
            remoteUserId = if (conversation.group) null else conversation.remoteUserId,
            displayName = conversation.title,
            photoStore = profilePhotoStore,
            refreshKey = profilePhotoRefreshKey,
            size = 54
        )
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    conversation.title,
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (conversation.lastActivityAt > 0) {
                    Text(
                        DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(conversation.lastActivityAt)),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Spacer(Modifier.height(5.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    conversation.lastMessage ?: "Sin mensajes",
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (conversation.unreadCount > 0) {
                    Spacer(Modifier.width(8.dp))
                    Box(
                        modifier = Modifier
                            .defaultMinSize(minWidth = 22.dp, minHeight = 22.dp)
                            .background(Color(0xFF25D366), CircleShape)
                            .padding(horizontal = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (conversation.unreadCount > 99) "99+" else conversation.unreadCount.toString(),
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
    HorizontalDivider(Modifier.padding(start = 88.dp, end = 20.dp), color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .65f))
}

@Composable
fun ContactsScreen(
    serverUrl: String,
    localAccountId: String,
    token: String,
    serverConnected: Boolean,
    profilePhotoStore: LocalProfilePhotoStore?,
    profilePhotoRefreshKey: Int,
    viewModel: AppViewModel,
    onOpenConversation: (String) -> Unit
) {
    var email by remember { mutableStateOf("") }
    var contacts by remember { mutableStateOf<List<ContactSearchResult>?>(null) }
    var loading by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var startError by remember { mutableStateOf<ContactStartFailure?>(null) }
    var startingContactId by remember { mutableStateOf<Long?>(null) }
    var diagnosticCopied by remember { mutableStateOf(false) }
    val clipboardManager = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val searchResults = contacts

    LaunchedEffect(diagnosticCopied) {
        if (diagnosticCopied) {
            delay(1_500)
            diagnosticCopied = false
        }
    }

    Column(Modifier.fillMaxSize()) {
        ScreenTitle("Contactos", "Busca personas por correo")
        SearchField(email, { email = it }, "Correo electrónico")
        Button(
            onClick = {
                scope.launch {
                    loading = true
                    errorMessage = null
                    startError = null
                    diagnosticCopied = false
                    contacts = null
                    try {
                        contacts = JChatApi.searchContacts(serverUrl, token, email)
                    } catch (exception: CancellationException) {
                        throw exception
                    } catch (exception: Exception) {
                        errorMessage = exception.message ?: "No se pudo buscar el contacto."
                    } finally {
                        loading = false
                    }
                }
            },
            enabled = serverConnected && email.isNotBlank() && !loading,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)
        ) {
            if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary
                )
                Spacer(Modifier.width(8.dp))
            }
            Text(if (loading) "Buscando…" else "Buscar")
        }
        when {
            !serverConnected -> EmptyState("Servidor no disponible", "Conéctate al servidor para buscar personas.")
            errorMessage != null -> EmptyState("No se pudo completar la búsqueda", errorMessage.orEmpty())
            searchResults == null -> EmptyState("Busca un contacto", "Escribe su correo completo para encontrarlo.")
            searchResults.isEmpty() -> EmptyState("Sin resultados", "No encontramos una cuenta verificada con ese correo.")
            else -> searchResults.forEach { contact ->
                ContactSearchItem(
                    contact = contact,
                    serverOrigin = serverUrl,
                    profilePhotoStore = profilePhotoStore,
                    profilePhotoRefreshKey = profilePhotoRefreshKey,
                    loading = startingContactId == contact.id,
                    enabled = startingContactId == null,
                    onStartConversation = {
                        scope.launch {
                            startingContactId = contact.id
                            startError = null
                            diagnosticCopied = false
                            try {
                                val conversationId = viewModel.startDirectConversation(
                                    serverOrigin = serverUrl,
                                    localAccountId = localAccountId,
                                    remoteUserId = contact.id.toString(),
                                    title = contact.username.trim().takeIf(String::isNotBlank)
                                        ?.let { "~ $it" } ?: "Contacto #${contact.id}",
                                    email = contact.email,
                                    username = contact.username
                                )
                                onOpenConversation(conversationId)
                            } catch (exception: CancellationException) {
                                throw exception
                            } catch (exception: Exception) {
                                startError = ContactStartFailure(
                                    message = contactStartErrorMessage(exception),
                                    diagnostic = buildSessionErrorDiagnostic(
                                        serverUrl = serverUrl,
                                        operation = "Iniciar conversación con contacto",
                                        reason = "direct_conversation_start_failed",
                                        failure = exception,
                                        nextAction = "conversation_not_opened"
                                    )
                                )
                            } finally {
                                startingContactId = null
                            }
                        }
                    }
                )
            }
        }
        startError?.let { failure ->
            Card(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer
                )
            ) {
                Column(
                    Modifier.fillMaxWidth().padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        "No se pudo iniciar el chat",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                    Text(
                        failure.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                    TextButton(
                        onClick = {
                            clipboardManager.setText(AnnotatedString(failure.diagnostic))
                            diagnosticCopied = true
                        }
                    ) {
                        MaterialSymbol(
                            if (diagnosticCopied) "check" else "content_copy",
                            size = 18.sp,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                        Text(
                            if (diagnosticCopied) "  Diagnóstico copiado"
                            else "  Copiar diagnóstico",
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                }
            }
        }
    }
}

private data class ContactStartFailure(
    val message: String,
    val diagnostic: String
)

private fun contactStartErrorMessage(exception: Exception): String {
    val apiFailure = exception as? JChatApiException
    val responseBody = apiFailure?.responseBody.orEmpty()
    val isHtmlResponse = apiFailure?.responseContentType
        ?.contains("text/html", ignoreCase = true) == true ||
        looksLikeHtml(responseBody) ||
        looksLikeHtml(exception.message.orEmpty())

    if (isHtmlResponse) {
        val status = apiFailure?.statusCode?.let { " (HTTP $it)" }.orEmpty()
        val endpoint = apiFailure?.let { " ${it.method} ${it.path}" }.orEmpty()
        return "El servidor devolvió una página HTML$status en lugar de la respuesta API esperada.$endpoint"
    }

    val detail = exception.message
        ?.lineSequence()
        ?.firstOrNull()
        ?.take(240)
        ?.takeIf(String::isNotBlank)
        ?: "No se pudo iniciar la conversación."
    return apiFailure?.let { "HTTP ${it.statusCode}: $detail" } ?: detail
}

private fun looksLikeHtml(value: String): Boolean {
    val trimmed = value.trimStart()
    return trimmed.startsWith("<!DOCTYPE html", ignoreCase = true) ||
        trimmed.startsWith("<html", ignoreCase = true)
}

@Composable
private fun ContactSearchItem(
    contact: ContactSearchResult,
    serverOrigin: String,
    profilePhotoStore: LocalProfilePhotoStore?,
    profilePhotoRefreshKey: Int,
    loading: Boolean,
    enabled: Boolean,
    onStartConversation: () -> Unit
) {
    val publicDisplayName = contact.username.trim().takeIf(String::isNotBlank)
        ?.let { "~ $it" } ?: contact.email
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        CachedProfileAvatar(
            serverOrigin = serverOrigin,
            remoteUserId = contact.id.toString(),
            displayName = publicDisplayName,
            photoStore = profilePhotoStore,
            refreshKey = profilePhotoRefreshKey,
            size = 52
        )
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            Text(publicDisplayName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(contact.email, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        OutlinedButton(onClick = onStartConversation, enabled = enabled) {
            if (loading) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            } else {
                Text("Chatear")
            }
        }
    }
    HorizontalDivider(Modifier.padding(start = 88.dp, end = 20.dp))
}

@Composable
fun CallsScreen() {
    Column(Modifier.fillMaxSize()) {
        ScreenTitle("Llamadas", "Historial de llamadas")
        LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
            item { EmptyState("Sin llamadas", "El historial de llamadas aparecerá aquí.") }
        }
    }
}

@Composable
fun SettingsScreen(
    onOpen: (String) -> Unit,
    dark: Boolean,
    onDarkChange: (Boolean) -> Unit,
    account: SavedAccount? = null,
    profilePhotoStore: LocalProfilePhotoStore? = null,
    profilePhotoRefreshKey: Int = 0
) {
    var profilePhotoLoadError by remember(account?.id) { mutableStateOf<String?>(null) }
    val profileAvatar by produceState<ImageBitmap?>(
        initialValue = null,
        account?.id,
        profilePhotoRefreshKey
    ) {
        try {
            value = withContext(Dispatchers.IO) {
                account?.let {
                    profilePhotoStore?.loadThumbnail(it.serverUrl, it.userId)?.asImageBitmap()
                }
            }
            profilePhotoLoadError = null
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: Exception) {
            profilePhotoLoadError = exception.message ?: "No se pudo cargar la foto local."
            value = null
        }
    }
    Column(Modifier.fillMaxSize()) {
        ScreenTitle("Ajustes", "Tu espacio, a tu manera")
        Row(Modifier.fillMaxWidth().clickable { onOpen("profile") }.padding(horizontal = 22.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            val avatar = profileAvatar
            if (avatar == null) {
                ContactAvatar(
                    account?.displayName?.take(1)?.uppercase().orEmpty().ifBlank { "J" },
                    0xFFD1F2E8,
                    size = 62
                )
            } else {
                Image(
                    bitmap = avatar,
                    contentDescription = "Foto de perfil local",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(62.dp).clip(CircleShape)
                )
            }
            Column(Modifier.weight(1f).padding(start = 14.dp)) {
                Text("Cuenta", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(
                    profilePhotoLoadError ?: "Ver perfil",
                    color = if (profilePhotoLoadError == null) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.error
                    }
                )
            }
            MaterialSymbol("chevron_right", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        SectionLabel("Preferencias")
        SettingRow("palette", "Apariencia", "Tema, colores y visualización") { onOpen("appearance") }
        SettingRow("notifications", "Notificaciones", "Sonidos y alertas") { onOpen("notifications") }
        SettingRow("shield_lock", "Privacidad y seguridad", "Controla quién puede verte") { onOpen("privacy") }
        SettingRow("code", "Modo de desarrollo", "Herramientas de diagnóstico por sección") { onOpen("development-mode") }
        SettingRow("key", "Identidad y recuperación", "Administra tus claves de identidad") { onOpen("identity-security") }
        SectionLabel("Cuenta")
        SettingRow("dns", "Servidor", "Dominio y detección automática del protocolo") { onOpen("server") }
        SettingRow("devices", "Dispositivos vinculados", "Administra tus sesiones activas") { onOpen("linked-devices") }
        SettingRow("account_circle", "Información personal", "Nombre, usuario y estado") { onOpen("profile") }
        SettingRow("system_update", "Actualizaciones", "Buscar e instalar nuevas versiones") { onOpen("updates") }
        SettingRow("info", "Acerca de JChat", "Información de la aplicación") { onOpen("about") }
    }
}

@Composable
private fun SettingRow(icon: String, title: String, subtitle: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 22.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        MaterialSymbol(icon, Modifier.width(38.dp), color = MaterialTheme.colorScheme.primary)
        Column(Modifier.weight(1f)) { Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold); Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        MaterialSymbol("chevron_right", color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
