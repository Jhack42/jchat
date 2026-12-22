package com.example.jchat.features

import android.Manifest
import android.app.NotificationManager
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.jchat.BuildConfig
import com.example.jchat.JChatApplication
import com.example.jchat.core.ui.ContactAvatar
import com.example.jchat.core.ui.MaterialSymbol
import com.example.jchat.core.navigation.MessageDeletionDiagnostic
import com.example.jchat.core.navigation.FileTransferDiagnostic
import com.example.jchat.data.call.CallManager
import com.example.jchat.data.call.CallUiStatus
import com.example.jchat.data.auth.SecureTokenStore
import com.example.jchat.data.auth.ServerConfigStore
import com.example.jchat.data.push.ChatNotificationPublisher
import com.example.jchat.data.push.NotificationDiagnosticEvent
import com.example.jchat.data.push.NotificationDiagnosticStore
import com.example.jchat.data.auth.SavedAccount
import com.example.jchat.data.local.ProfileAvatarContact
import com.example.jchat.data.local.ProfileAvatarContactDiscoveryDiagnostic
import com.example.jchat.data.local.SqlCipherChatStore
import com.example.jchat.data.media.LocalProfileImageMetadata
import com.example.jchat.data.media.LocalProfilePhotoStore
import com.example.jchat.data.media.GoogleAvatarDownloader
import com.example.jchat.data.settings.DevelopmentModeSettings
import com.example.jchat.data.update.GithubReleaseService
import com.example.jchat.data.update.UpdateCheckResult
import com.example.jchat.core.ui.SectionLabel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date
import android.widget.Toast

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
                NotificationDiagnosticsScreen()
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
                AboutVersionInfo()
            }
        }
    }
}

@Composable
private fun AboutVersionInfo() {
    val scope = rememberCoroutineScope()
    val releaseService = remember { GithubReleaseService() }
    var checkResult by remember { mutableStateOf<UpdateCheckResult?>(null) }
    var checking by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }

    suspend fun checkForUpdate() {
        checking = true
        error = null
        try {
            checkResult = releaseService.checkForUpdate(BuildConfig.VERSION_NAME)
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: Exception) {
            error = exception.message ?: "No se pudo consultar GitHub."
            checkResult = null
        } finally {
            checking = false
        }
    }

    LaunchedEffect(Unit) {
        checkForUpdate()
    }

    Column(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            "Versión actual: ${BuildConfig.VERSION_NAME}",
            style = MaterialTheme.typography.bodyMedium
        )
        when {
            checking -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            error != null -> Text(
                "No se pudo consultar la versión disponible: $error",
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall
            )
            checkResult?.updateAvailable == true -> {
                Text(
                    "Versión disponible: ${checkResult!!.release.tagName}",
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    "Hay una actualización para instalar.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall
                )
            }
            checkResult != null -> {
                Text(
                    "Última versión: ${checkResult!!.release.tagName}",
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    "JChat está actualizado.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
        TextButton(
            onClick = { scope.launch { checkForUpdate() } },
            enabled = !checking
        ) {
            Text(if (checking) "Comprobando…" else "Buscar actualización")
        }
    }
}

@Composable
private fun NotificationDiagnosticsScreen() {
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    var events by remember { mutableStateOf(NotificationDiagnosticStore.read(context)) }
    var readiness by remember { mutableStateOf(notificationReadiness(context)) }
    var scanSummary by remember { mutableStateOf(NotificationScanSummary()) }
    var scanning by remember { mutableStateOf(false) }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val scope = rememberCoroutineScope()

    DisposableEffect(context) {
        var active = true
        val unregister = NotificationDiagnosticStore.observe(context) {
            val latestEvents = NotificationDiagnosticStore.read(context)
            mainHandler.post {
                if (active) events = latestEvents
            }
        }
        onDispose {
            active = false
            unregister()
        }
    }

    fun refresh() {
        scope.launch {
            scanning = true
            scanSummary = scanNotificationSnapshot(context)
            events = NotificationDiagnosticStore.read(context)
            readiness = notificationReadiness(context)
            scanning = false
        }
    }

    LaunchedEffect(context) {
        scanSummary = scanNotificationSnapshot(context)
        events = NotificationDiagnosticStore.read(context)
        readiness = notificationReadiness(context)
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Text(
            "Estado actual",
            Modifier.padding(start = 22.dp, top = 18.dp, bottom = 8.dp),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold
        )
        Card(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 4.dp)) {
            Column(Modifier.fillMaxWidth().padding(14.dp)) {
                NotificationReadinessRow(
                    "Firebase Cloud Messaging",
                    if (readiness.fcmConfigured) "Configurado" else "Sin configuración"
                )
                NotificationReadinessRow("Permiso Android", readiness.permission)
                NotificationReadinessRow(
                    "Notificaciones de JChat",
                    if (readiness.appNotificationsEnabled) "Habilitadas" else "Deshabilitadas"
                )
                NotificationReadinessRow("Canal Mensajes", readiness.channel)
                NotificationReadinessRow(
                    "Notificaciones activas de JChat",
                    scanSummary.activeNotifications?.toString() ?: "No se pudieron consultar"
                )
                NotificationReadinessRow(
                    "Mensajes entrantes sin leer",
                    scanSummary.unreadMessages?.let { count ->
                        "$count en ${scanSummary.unreadConversations} conversaciones"
                    } ?: "No se pudieron consultar"
                )
            }
        }
        Text(
            "FCM_RECEIVE confirma que el push llegó al teléfono. Si no aparece, revisa el " +
                "registro del token y el envío desde el servidor. NOTIFICATION_PUBLISH indica " +
                "si Android bloqueó, omitió o aceptó la publicación. «POSTED» confirma la " +
                "solicitud al sistema, no que el fabricante la muestre visualmente. El escaneo " +
                    "también busca avisos de JChat que sigan activos y mensajes no leídos locales; " +
                    "Android no permite consultar desde aquí el historial de avisos ya descartados. " +
                    "La prueba manual publica avisos locales y no comprueba la entrega FCM.",
            Modifier.padding(horizontal = 22.dp, vertical = 10.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall
        )
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp),
            horizontalArrangement = Arrangement.End
        ) {
            TextButton(onClick = ::refresh, enabled = !scanning) {
                Text(if (scanning) "Buscando…" else "Buscar anteriores")
            }
            TextButton(
                onClick = {
                    val report = buildNotificationDiagnosticReport(
                        readiness,
                        scanSummary,
                        events
                    )
                    clipboardManager.setText(AnnotatedString(report))
                    Toast.makeText(context, "Diagnóstico copiado", Toast.LENGTH_SHORT).show()
                }
            ) {
                Text("Copiar")
            }
            TextButton(
                onClick = {
                    if (NotificationDiagnosticStore.clear(context)) {
                        refresh()
                        Toast.makeText(context, "Historial limpiado", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(
                            context,
                            "No se pudo limpiar el historial",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            ) {
                Text("Limpiar")
            }
        }
        if ((scanSummary.unreadMessages ?: 0) > 0) {
            OutlinedButton(
                onClick = {
                    scope.launch {
                        scanning = true
                        try {
                            val attempted = publishUnreadForDiagnostics(context)
                            Toast.makeText(
                                context,
                                if (attempted > 0) {
                                    "Se solicitó publicar un aviso por conversación pendiente"
                                } else {
                                    "No hay conversaciones pendientes para probar"
                                },
                                Toast.LENGTH_LONG
                            ).show()
                        } catch (cancelled: CancellationException) {
                            scanning = false
                            throw cancelled
                        } catch (exception: Exception) {
                            Toast.makeText(
                                context,
                                "Falló la prueba: ${exception.javaClass.simpleName}",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                        scanSummary = scanNotificationSnapshot(context)
                        events = NotificationDiagnosticStore.read(context)
                        readiness = notificationReadiness(context)
                        scanning = false
                    }
                },
                enabled = !scanning,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 4.dp)
            ) {
                Text("Probar aviso con mensajes no leídos")
            }
        }
        Text(
            "Eventos recientes",
            Modifier.padding(start = 22.dp, top = 8.dp, bottom = 6.dp),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold
        )
        if (events.isEmpty()) {
            Text(
                "Todavía no hay eventos. Si nunca aparece FCM_RECEIVE, el push no está " +
                    "llegando al servicio de este dispositivo.",
                Modifier.padding(horizontal = 22.dp, vertical = 8.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall
            )
        } else {
            events.forEach { event ->
                Card(
                    Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 4.dp)
                ) {
                    Column(Modifier.fillMaxWidth().padding(12.dp)) {
                        Text(
                            "${event.stage} · ${event.status}",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            event.detail,
                            Modifier.padding(top = 3.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall
                        )
                        Text(
                            DateFormat.getDateTimeInstance()
                                .format(Date(event.timestamp)),
                            Modifier.padding(top = 4.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(18.dp))
    }
}

private data class NotificationReadiness(
    val fcmConfigured: Boolean,
    val permission: String,
    val appNotificationsEnabled: Boolean,
    val channel: String
)

private data class NotificationScanSummary(
    val activeNotifications: Int? = null,
    val unreadMessages: Int? = null,
    val unreadConversations: Int? = null
)

private suspend fun scanNotificationSnapshot(
    context: android.content.Context
): NotificationScanSummary = withContext(Dispatchers.IO) {
    val appContext = context.applicationContext
    val notificationManager = appContext.getSystemService(NotificationManager::class.java)
    val activeCount = try {
        notificationManager?.activeNotifications
            ?.count { it.notification.channelId == ChatNotificationPublisher.CHANNEL_ID }
    } catch (exception: SecurityException) {
        NotificationDiagnosticStore.record(
            appContext,
            "ACTIVE_NOTIFICATION_SCAN",
            "ERROR",
            "Android no permitió consultar los avisos activos: ${exception.javaClass.simpleName}."
        )
        null
    }
    if (activeCount != null) {
        NotificationDiagnosticStore.record(
            appContext,
            "ACTIVE_NOTIFICATION_SCAN",
            if (activeCount > 0) "FOUND" else "NONE",
            "Se encontraron $activeCount avisos de JChat que siguen activos en Android."
        )
    } else if (notificationManager == null) {
        NotificationDiagnosticStore.record(
            appContext,
            "ACTIVE_NOTIFICATION_SCAN",
            "ERROR",
            "Android no proporcionó NotificationManager."
        )
    }

    val application = appContext as? JChatApplication
    if (application == null) {
        NotificationDiagnosticStore.record(
            appContext,
            "LOCAL_UNREAD_SCAN",
            "ERROR",
            "No se pudo acceder al almacenamiento local de JChat."
        )
        return@withContext NotificationScanSummary(activeNotifications = activeCount)
    }
    try {
        val serverUrl = ServerConfigStore(appContext).readUrl()
        val account = SecureTokenStore(appContext).activeAccount(serverUrl)
        if (account == null) {
            NotificationDiagnosticStore.record(
                appContext,
                "LOCAL_UNREAD_SCAN",
                "SKIPPED",
                "No hay una cuenta activa para revisar mensajes locales."
            )
            return@withContext NotificationScanSummary(activeNotifications = activeCount)
        }
        val unread = application.localChatStore.conversations(account.id)
            .filter { it.unreadCount > 0 }
        val unreadMessages = unread.sumOf { it.unreadCount }
        NotificationDiagnosticStore.record(
            appContext,
            "LOCAL_UNREAD_SCAN",
            if (unreadMessages > 0) "FOUND" else "NONE",
            "Se encontraron $unreadMessages mensajes no leídos en ${unread.size} conversaciones."
        )
        NotificationScanSummary(
            activeNotifications = activeCount,
            unreadMessages = unreadMessages,
            unreadConversations = unread.size
        )
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (exception: Exception) {
        NotificationDiagnosticStore.record(
            appContext,
            "LOCAL_UNREAD_SCAN",
            "ERROR",
            "Falló la consulta local: ${exception.javaClass.simpleName}."
        )
        NotificationScanSummary(activeNotifications = activeCount)
    }
}

private suspend fun publishUnreadForDiagnostics(
    context: android.content.Context
): Int = withContext(Dispatchers.IO) {
    val appContext = context.applicationContext
    try {
        val application = appContext as? JChatApplication
        if (application == null) {
            error("No se pudo acceder al almacenamiento local de JChat.")
        }
        val serverUrl = ServerConfigStore(appContext).readUrl()
        val account = SecureTokenStore(appContext).activeAccount(serverUrl)
        if (account == null) {
            NotificationDiagnosticStore.record(
                appContext,
                "DIAGNOSTIC_PUBLISH",
                "SKIPPED",
                "No hay una cuenta activa para probar la publicación."
            )
            return@withContext 0
        }
        val conversations = application.localChatStore.conversations(account.id)
            .filter { it.unreadCount > 0 }
        if (conversations.isEmpty()) {
            NotificationDiagnosticStore.record(
                appContext,
                "DIAGNOSTIC_PUBLISH",
                "SKIPPED",
                "No hay mensajes entrantes sin leer para probar."
            )
            return@withContext 0
        }
        conversations.forEach { conversation ->
            val serverOrigin = application.localChatStore.conversationServerOrigin(
                conversation.id,
                account.id
            )
            ChatNotificationPublisher.showRecovered(
                appContext,
                application.localChatStore,
                serverOrigin,
                account.id,
                conversation.id,
                allowWhileForeground = true
            )
        }
        NotificationDiagnosticStore.record(
            appContext,
            "DIAGNOSTIC_PUBLISH",
            "REQUESTED",
            "Se probó publicar una notificación por cada conversación con mensajes no leídos."
        )
        conversations.size
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (exception: Exception) {
        NotificationDiagnosticStore.record(
            appContext,
            "DIAGNOSTIC_PUBLISH",
            "ERROR",
            "Falló la prueba de publicación: ${exception.javaClass.simpleName}."
        )
        throw exception
    }
}

private fun notificationReadiness(context: android.content.Context): NotificationReadiness {
    val permission = when {
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU -> "No requerido en esta versión"
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED -> "Concedido"
        else -> "Denegado"
    }
    val channel = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
        "No se usan canales en esta versión"
    } else {
        val notificationChannel = context.getSystemService(NotificationManager::class.java)
            ?.getNotificationChannel(ChatNotificationPublisher.CHANNEL_ID)
        when {
            notificationChannel == null -> "Aún no creado"
            notificationChannel.importance == NotificationManager.IMPORTANCE_NONE ->
                "Bloqueado en los ajustes de Android"
            else -> "Habilitado (importancia ${notificationChannel.importance})"
        }
    }
    return NotificationReadiness(
        fcmConfigured = BuildConfig.FCM_ENABLED,
        permission = permission,
        appNotificationsEnabled = NotificationManagerCompat.from(context)
            .areNotificationsEnabled(),
        channel = channel
    )
}

private fun buildNotificationDiagnosticReport(
    readiness: NotificationReadiness,
    scanSummary: NotificationScanSummary,
    events: List<NotificationDiagnosticEvent>
): String = buildString {
    appendLine("JChat notification diagnostic")
    appendLine("fcm_configured=${readiness.fcmConfigured}")
    appendLine("notification_permission=${readiness.permission}")
    appendLine("app_notifications_enabled=${readiness.appNotificationsEnabled}")
    appendLine("message_channel=${readiness.channel}")
    appendLine("active_jchat_notifications=${scanSummary.activeNotifications ?: "unknown"}")
    appendLine("local_unread_messages=${scanSummary.unreadMessages ?: "unknown"}")
    appendLine("local_unread_conversations=${scanSummary.unreadConversations ?: "unknown"}")
    appendLine("events:")
    events.asReversed().forEach { event ->
        appendLine(
            "${DateFormat.getDateTimeInstance().format(Date(event.timestamp))} | " +
                "${event.stage} | ${event.status} | ${event.detail}"
        )
    }
}

@Composable
private fun NotificationReadinessRow(label: String, value: String) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall)
        Text(
            value,
            Modifier.padding(start = 12.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall
        )
    }
}

@Composable
fun DevelopmentModeScreen(
    settings: DevelopmentModeSettings,
    onSettingsChange: (DevelopmentModeSettings) -> Unit,
    onBack: () -> Unit,
    messageDeletionDiagnostics: List<MessageDeletionDiagnostic> = emptyList(),
    onClearMessageDeletionDiagnostics: () -> Unit = {},
    fileTransferDiagnostics: List<FileTransferDiagnostic> = emptyList(),
    onClearFileTransferDiagnostics: () -> Unit = {}
) {
    var selectedDeletionDiagnostic by remember { mutableStateOf<MessageDeletionDiagnostic?>(null) }
    val clipboardManager = LocalClipboardManager.current
    val context = LocalContext.current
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
        if (settings.enabled) {
            SectionLabel("Diagnóstico: envío de archivos")
            Text(
                "Registra preparación, compresión, estado de Realtime, aceptación y ACKs " +
                    "de transferencias de video, audio y otros archivos. Copia el resultado " +
                    "después de reproducir el problema.",
                Modifier.padding(horizontal = 22.dp, vertical = 8.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall
            )
            if (fileTransferDiagnostics.isEmpty()) {
                Text(
                    "Todavía no hay intentos de envío en esta sesión.",
                    Modifier.padding(horizontal = 22.dp, vertical = 8.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall
                )
            } else {
                fileTransferDiagnostics.forEach { diagnostic ->
                    Card(
                        Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 5.dp)
                    ) {
                        Column(Modifier.fillMaxWidth().padding(14.dp)) {
                            Text(
                                diagnostic.fileName,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                "${diagnostic.stage} · ${diagnostic.state} · " +
                                    "${diagnostic.acknowledgedChunks ?: 0}/" +
                                    "${diagnostic.totalChunks ?: "?"} fragmentos",
                                Modifier.padding(top = 3.dp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodySmall
                            )
                            Text(
                                diagnostic.detail.substringBefore('\n').take(240),
                                Modifier.padding(top = 4.dp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 3
                            )
                            Text(
                                "Realtime: ${diagnostic.realtimeState ?: "sin estado"} · " +
                                    DateFormat.getDateTimeInstance()
                                        .format(Date(diagnostic.updatedAt)),
                                Modifier.padding(top = 4.dp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.labelSmall
                            )
                            TextButton(
                                onClick = {
                                    clipboardManager.setText(
                                        AnnotatedString(diagnostic.clipboardText())
                                    )
                                    Toast.makeText(
                                        context,
                                        "Diagnóstico copiado",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                },
                                modifier = Modifier.align(Alignment.End)
                            ) {
                                Text("Copiar diagnóstico")
                            }
                        }
                    }
                }
                TextButton(
                    onClick = onClearFileTransferDiagnostics,
                    modifier = Modifier.align(Alignment.End).padding(horizontal = 14.dp)
                ) {
                    Text("Limpiar diagnósticos de archivos")
                }
            }
        }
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

private data class LoadedProfilePhoto(
    val avatar: ImageBitmap?,
    val metadata: LocalProfileImageMetadata?,
    val hasCustomPhoto: Boolean,
    val hasGooglePhoto: Boolean,
    val selectedSource: String,
    val activePhotoChanged: Boolean,
    val downloadError: String?
)

@Composable
private fun ProfilePhotoSourceOption(
    title: String,
    subtitle: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Row(
        Modifier.fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 24.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = onClick, enabled = enabled)
        Column(Modifier.weight(1f).padding(start = 8.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
fun MyProfileScreen(
    account: SavedAccount,
    chatStore: SqlCipherChatStore,
    profilePhotoRefreshKey: Int = 0,
    onBack: () -> Unit,
    onLocalProfilePhotoChanged: (LocalProfileImageMetadata?, Boolean) -> Unit = { _, _ -> },
    onProfileSharingChanged: () -> Unit = {},
    onCopyProfileAvatarDiagnostic: (String, String?) -> String = { _, _ -> "" },
    onResendProfileAvatarUpdate: () -> Unit = {},
    onPrepareProfileAvatarContacts: suspend (String, String, String) -> String? =
        { _, _, _ -> null },
    onSaveUsername: suspend (String) -> Boolean
) {
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val photoStore = remember(context, chatStore) { LocalProfilePhotoStore(context, chatStore) }
    var avatar by remember(account.id) { mutableStateOf<ImageBitmap?>(null) }
    var hasLocalPhoto by remember(account.id) { mutableStateOf(false) }
    var hasGooglePhoto by remember(account.id) { mutableStateOf(false) }
    var selectedPhotoSource by remember(account.id) { mutableStateOf("CUSTOM") }
    var loading by remember(account.id) { mutableStateOf(true) }
    var savingPhoto by remember { mutableStateOf(false) }
    var errorMessage by remember(account.id) { mutableStateOf<String?>(null) }
    var username by remember(account.id) { mutableStateOf(account.username) }
    var savingUsername by remember(account.id) { mutableStateOf(false) }
    var usernameMessage by remember(account.id) { mutableStateOf<String?>(null) }
    var usernameError by remember(account.id) { mutableStateOf<String?>(null) }
    var usernameDeliveryFailed by remember(account.id) { mutableStateOf(false) }
    var ownerIdentityRef by remember(account.id) { mutableStateOf<String?>(null) }
    var sharingEnabled by remember(account.id) { mutableStateOf(false) }
    var profileContacts by remember(account.id) { mutableStateOf<List<ProfileAvatarContact>>(emptyList()) }
    var profileUpdateRequested by remember(account.id) { mutableStateOf(false) }
    var contactDiscoveryDiagnostics by remember(account.id) {
        mutableStateOf<List<ProfileAvatarContactDiscoveryDiagnostic>?>(null)
    }
    var loadingContactDiagnostics by remember(account.id) { mutableStateOf(false) }
    var contactDiagnosticError by remember(account.id) { mutableStateOf<String?>(null) }
    val imagePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                savingPhoto = true
                errorMessage = null
                try {
                    val savedPhoto = withContext(Dispatchers.IO) {
                        photoStore.saveSourceFromUri(
                            account.serverUrl,
                            account.userId,
                            "CUSTOM",
                            context.contentResolver,
                            uri
                        )
                        check(photoStore.copySourceToActive(
                            account.serverUrl,
                            account.userId,
                            "CUSTOM"
                        )) { "No se pudo activar la foto personalizada." }
                        chatStore.saveProfilePhotoPreferences(
                            account.serverUrl,
                            account.userId,
                            "CUSTOM",
                            account.picture
                        )
                        photoStore.loadThumbnail(account.serverUrl, account.userId)?.asImageBitmap() to
                            photoStore.metadata(account.serverUrl, account.userId)
                    }
                    avatar = savedPhoto.first
                    hasLocalPhoto = true
                    selectedPhotoSource = "CUSTOM"
                    onLocalProfilePhotoChanged(savedPhoto.second, false)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (exception: Exception) {
                    errorMessage = exception.message ?: "No se pudo actualizar la foto de perfil."
                } finally {
                    savingPhoto = false
                }
            }
        }
    }

    fun selectPhotoSource(source: String) {
        scope.launch {
            savingPhoto = true
            errorMessage = null
            try {
                val selectedPhoto = withContext(Dispatchers.IO) {
                    if (source == "GOOGLE") {
                        val preferences = chatStore.profilePhotoPreferences(
                            account.serverUrl,
                            account.userId
                        )
                        val cachedGooglePhoto = photoStore.sourceMetadata(
                            account.serverUrl,
                            account.userId,
                            "GOOGLE"
                        )
                        if (cachedGooglePhoto == null ||
                            (account.picture != null && preferences?.second != account.picture)
                        ) {
                            val googleUrl = account.picture
                                ?: error("Esta cuenta no tiene una foto de Google disponible.")
                            val bytes = GoogleAvatarDownloader.download(googleUrl)
                            photoStore.saveSourceFromBytes(
                                account.serverUrl,
                                account.userId,
                                "GOOGLE",
                                bytes
                            )
                        }
                    }
                    check(photoStore.copySourceToActive(
                        account.serverUrl,
                        account.userId,
                        source
                    )) {
                        if (source == "GOOGLE") "No se pudo activar la foto de Google."
                        else "Primero añade una foto personalizada."
                    }
                    chatStore.saveProfilePhotoPreferences(
                        account.serverUrl,
                        account.userId,
                        source,
                        account.picture
                            ?: chatStore.profilePhotoPreferences(
                                account.serverUrl,
                                account.userId
                            )?.second
                    )
                    Triple(
                        photoStore.loadThumbnail(account.serverUrl, account.userId)?.asImageBitmap(),
                        photoStore.metadata(account.serverUrl, account.userId),
                        photoStore.sourceMetadata(account.serverUrl, account.userId, "GOOGLE") != null
                    )
                }
                avatar = selectedPhoto.first
                selectedPhotoSource = source
                hasGooglePhoto = selectedPhoto.third
                onLocalProfilePhotoChanged(selectedPhoto.second, false)
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                errorMessage = exception.message ?: "No se pudo cambiar la foto de perfil."
            } finally {
                savingPhoto = false
            }
        }
    }

    fun deleteCustomPhoto() {
        scope.launch {
            savingPhoto = true
            errorMessage = null
            val previousSource = selectedPhotoSource
            try {
                val result = withContext(Dispatchers.IO) {
                    var source = selectedPhotoSource
                    if (source == "CUSTOM") {
                        val googleUrl = account.picture
                        val preferences = chatStore.profilePhotoPreferences(
                            account.serverUrl,
                            account.userId
                        )
                        val cachedGooglePhoto = photoStore.sourceMetadata(
                            account.serverUrl,
                            account.userId,
                            "GOOGLE"
                        )
                        if (googleUrl != null || cachedGooglePhoto != null) {
                            if (
                                cachedGooglePhoto == null ||
                                (googleUrl != null && preferences?.second != googleUrl)
                            ) {
                                val currentGoogleUrl = googleUrl
                                    ?: error("No se pudo actualizar la foto de Google.")
                                val bytes = GoogleAvatarDownloader.download(currentGoogleUrl)
                                photoStore.saveSourceFromBytes(
                                    account.serverUrl,
                                    account.userId,
                                    "GOOGLE",
                                    bytes
                                )
                            }
                            check(photoStore.copySourceToActive(
                                account.serverUrl,
                                account.userId,
                                "GOOGLE"
                            )) { "No se pudo activar la foto de Google." }
                            source = "GOOGLE"
                        } else {
                            photoStore.delete(account.serverUrl, account.userId)
                        }
                        chatStore.saveProfilePhotoPreferences(
                            account.serverUrl,
                            account.userId,
                            source,
                            account.picture ?: preferences?.second
                        )
                    }
                    photoStore.deleteSource(account.serverUrl, account.userId, "CUSTOM")
                    Triple(
                        photoStore.loadThumbnail(account.serverUrl, account.userId)?.asImageBitmap(),
                        photoStore.metadata(account.serverUrl, account.userId),
                        source
                    )
                }
                avatar = result.first
                hasLocalPhoto = false
                selectedPhotoSource = result.third
                hasGooglePhoto = hasGooglePhoto || result.third == "GOOGLE"
                if (previousSource == "CUSTOM") {
                    onLocalProfilePhotoChanged(result.second, false)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (exception: Exception) {
                errorMessage = exception.message ?: "No se pudo eliminar la foto personalizada."
            } finally {
                savingPhoto = false
            }
        }
    }

    LaunchedEffect(account.id, account.serverUrl, account.userId, profilePhotoRefreshKey) {
        loading = true
        errorMessage = null
        try {
            val localPhoto = withContext(Dispatchers.IO) {
                val activeBeforePreparation = photoStore.metadata(account.serverUrl, account.userId)
                val customMetadata = photoStore.sourceMetadata(
                    account.serverUrl,
                    account.userId,
                    "CUSTOM"
                )
                if (customMetadata == null && activeBeforePreparation != null) {
                    photoStore.copyActiveToSource(
                        account.serverUrl,
                        account.userId,
                        "CUSTOM"
                    )
                }
                var googleDownloadError: String? = null
                if (account.picture != null) {
                    try {
                        photoStore.prepareGoogleAvatar(
                            account.serverUrl,
                            account.userId,
                            account.picture
                        )
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (exception: Exception) {
                        googleDownloadError = exception.message
                    }
                }
                val activeMetadata = photoStore.metadata(account.serverUrl, account.userId)
                val previousPreferences = chatStore.profilePhotoPreferences(
                    account.serverUrl,
                    account.userId
                )
                var source = previousPreferences?.first
                    ?: if (activeMetadata != null) "CUSTOM"
                    else if (account.picture != null) "GOOGLE"
                    else "CUSTOM"
                val customAvailable = photoStore.sourceMetadata(
                    account.serverUrl,
                    account.userId,
                    "CUSTOM"
                ) != null
                val googleAvailable = photoStore.sourceMetadata(
                    account.serverUrl,
                    account.userId,
                    "GOOGLE"
                ) != null
                if (source == "CUSTOM" && !customAvailable && googleAvailable) {
                    source = "GOOGLE"
                }
                chatStore.saveProfilePhotoPreferences(
                    account.serverUrl,
                    account.userId,
                    source,
                    previousPreferences?.second
                )
                if ((source == "GOOGLE" && googleAvailable) ||
                    (source == "CUSTOM" && customAvailable)
                ) {
                    check(photoStore.copySourceToActive(account.serverUrl, account.userId, source)) {
                        "No se pudo activar la foto de perfil seleccionada."
                    }
                }
                val activeAfterSelection = photoStore.metadata(account.serverUrl, account.userId)
                LoadedProfilePhoto(
                    avatar = photoStore.loadThumbnail(account.serverUrl, account.userId)?.asImageBitmap(),
                    metadata = activeAfterSelection,
                    hasCustomPhoto = customAvailable,
                    hasGooglePhoto = googleAvailable,
                    selectedSource = source,
                    activePhotoChanged = activeBeforePreparation?.sha256 != activeAfterSelection?.sha256,
                    downloadError = googleDownloadError
                )
            }
            avatar = localPhoto.avatar
            hasLocalPhoto = localPhoto.hasCustomPhoto
            hasGooglePhoto = localPhoto.hasGooglePhoto
            selectedPhotoSource = localPhoto.selectedSource
            if (localPhoto.activePhotoChanged) {
                onLocalProfilePhotoChanged(localPhoto.metadata, false)
            }
            localPhoto.downloadError?.let { errorMessage = it }
            val settings = withContext(Dispatchers.IO) {
                val identityRef = onPrepareProfileAvatarContacts(
                    account.id,
                    account.serverUrl,
                    account.userId
                ) ?: chatStore.accountIdentityRef(account.serverUrl, account.userId)
                identityRef?.let {
                    chatStore.syncProfileAvatarContactsFromChats(it, account.id)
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
        } catch (cancelled: CancellationException) {
            throw cancelled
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
                Modifier.fillMaxWidth()
                    .weight(1f)
                    .padding(top = 24.dp)
                    .verticalScroll(rememberScrollState()),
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
                if (account.picture != null) {
                    ProfilePhotoSourceOption(
                        title = "Foto de Google",
                        subtitle = if (hasGooglePhoto) {
                            "Descargada y guardada en este dispositivo"
                        } else {
                            "Se descargará y guardará en este dispositivo"
                        },
                        selected = selectedPhotoSource == "GOOGLE",
                        enabled = !savingPhoto,
                        onClick = { selectPhotoSource("GOOGLE") }
                    )
                }
                if (hasLocalPhoto) {
                    ProfilePhotoSourceOption(
                        title = "Foto personalizada",
                        subtitle = "Guardada en este dispositivo",
                        selected = selectedPhotoSource == "CUSTOM",
                        enabled = !savingPhoto,
                        onClick = { selectPhotoSource("CUSTOM") }
                    )
                }
                if (hasLocalPhoto) {
                    OutlinedButton(
                        onClick = ::deleteCustomPhoto,
                        enabled = !savingPhoto,
                        modifier = Modifier.padding(top = 8.dp)
                    ) {
                        Text("Eliminar foto personalizada")
                    }
                }
                Text(
                    account.displayName,
                    Modifier.padding(top = 20.dp),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    "Este es el nombre público que verán tus contactos.",
                    Modifier.padding(top = 4.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    account.email,
                    Modifier.padding(top = 4.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = username,
                    onValueChange = {
                        username = it
                        usernameMessage = null
                        usernameError = null
                    },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
                    label = { Text("Nombre de usuario") },
                    prefix = { Text("~ ") },
                    singleLine = true,
                    enabled = !savingUsername
                )
                Text(
                    "Usa de 3 a 50 letras, números o guiones bajos.",
                    Modifier.fillMaxWidth().padding(horizontal = 24.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Button(
                    onClick = {
                        scope.launch {
                            savingUsername = true
                            usernameError = null
                            usernameMessage = null
                            usernameDeliveryFailed = false
                            try {
                                val savedUsername = username.trim()
                                val delivered = onSaveUsername(savedUsername)
                                username = savedUsername
                                usernameDeliveryFailed = !delivered
                                usernameMessage = if (delivered) {
                                    "Nombre actualizado y actualización enviada a Realtime."
                                } else {
                                    "Nombre guardado, pero no se pudo enviar la actualización a Realtime."
                                }
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (exception: Exception) {
                                usernameError = exception.message
                                    ?: "No se pudo actualizar el nombre de usuario."
                            } finally {
                                savingUsername = false
                            }
                        }
                    },
                    enabled = !savingUsername &&
                        username.trim().matches(Regex("^[a-zA-Z0-9_]{3,50}$")) &&
                        username.trim() != account.username,
                    modifier = Modifier.padding(top = 8.dp)
                ) {
                    if (savingUsername) {
                        CircularProgressIndicator(
                            Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(if (savingUsername) "Guardando nombre…" else "Guardar nombre")
                }
                usernameMessage?.let { message ->
                    Text(
                        message,
                        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 6.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                if (usernameDeliveryFailed) {
                    TextButton(
                        enabled = !savingUsername,
                        onClick = {
                            scope.launch {
                                savingUsername = true
                                usernameError = null
                                try {
                                    val delivered = onSaveUsername(username.trim())
                                    usernameDeliveryFailed = !delivered
                                    usernameMessage = if (delivered) {
                                        "Actualización enviada a Realtime."
                                    } else {
                                        "Realtime sigue sin aceptar la actualización."
                                    }
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (exception: Exception) {
                                    usernameError = exception.message
                                        ?: "No se pudo reenviar la actualización del nombre."
                                } finally {
                                    savingUsername = false
                                }
                            }
                        }
                    ) { Text("Reintentar envío") }
                }
                usernameError?.let { error ->
                    Text(
                        error,
                        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 6.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                Text(
                    "Las fotos se guardan en este dispositivo. El servidor Realtime solo retransmite actualizaciones a contactos autorizados.",
                    Modifier.padding(top = 12.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                HorizontalDivider(Modifier.padding(horizontal = 24.dp, vertical = 18.dp))
                Text(
                    "Compartir foto con contactos",
                    Modifier.fillMaxWidth().padding(horizontal = 24.dp),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    "La imagen y sus metadatos viajan por Realtime/TLS; no se almacenan en el servidor y solo se envían a los contactos que autorices.",
                    Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 6.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "Compartir foto con los contactos seleccionados",
                            style = MaterialTheme.typography.titleSmall
                        )
                        Text(
                            if (sharingEnabled) "Compartir está activado."
                            else "Compartir está desactivado; puedes preparar la selección.",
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
                Card(
                    Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 6.dp)
                ) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "Contactos",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    "${profileContacts.count { it.allowed }} de ${profileContacts.size} seleccionados",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "Seleccionar todos",
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Checkbox(
                                    checked = profileContacts.isNotEmpty() &&
                                        profileContacts.all { it.allowed },
                                    enabled = ownerIdentityRef != null && profileContacts.isNotEmpty(),
                                    onCheckedChange = { selectAll ->
                                        val ownerRef = ownerIdentityRef ?: return@Checkbox
                                        scope.launch {
                                            withContext(Dispatchers.IO) {
                                                profileContacts
                                                    .filter { it.allowed != selectAll }
                                                    .forEach { contact ->
                                                        chatStore.setProfileAvatarContactAllowed(
                                                            ownerRef,
                                                            contact.identityRef,
                                                            selectAll
                                                        )
                                                    }
                                            }
                                            profileContacts = profileContacts.map {
                                                it.copy(allowed = selectAll)
                                            }
                                            onProfileSharingChanged()
                                        }
                                    }
                                )
                            }
                        }
                        if (profileContacts.isEmpty()) {
                            Text(
                                "No se encontraron contactos con identidad JChat en tus chats directos.",
                                Modifier.padding(vertical = 8.dp),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            profileContacts.forEach { contact ->
                                Row(
                                    Modifier.fillMaxWidth().padding(vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Checkbox(
                                        checked = contact.allowed,
                                        enabled = ownerIdentityRef != null,
                                        onCheckedChange = { allowed ->
                                            val ownerRef = ownerIdentityRef ?: return@Checkbox
                                            scope.launch {
                                                withContext(Dispatchers.IO) {
                                                    chatStore.setProfileAvatarContactAllowed(
                                                        ownerRef,
                                                        contact.identityRef,
                                                        allowed
                                                    )
                                                }
                                                profileContacts = profileContacts.map {
                                                    if (it.identityRef == contact.identityRef) {
                                                        it.copy(allowed = allowed)
                                                    } else {
                                                        it
                                                    }
                                                }
                                                onProfileSharingChanged()
                                            }
                                        }
                                    )
                                    Column(Modifier.weight(1f)) {
                                        Text(contact.displayName, style = MaterialTheme.typography.bodyMedium)
                                        Text(
                                            contact.identityRef.takeLast(12),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                OutlinedButton(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp),
                    enabled = !loadingContactDiagnostics,
                    onClick = {
                        if (contactDiscoveryDiagnostics != null) {
                            contactDiscoveryDiagnostics = null
                            contactDiagnosticError = null
                        } else {
                            loadingContactDiagnostics = true
                            contactDiagnosticError = null
                            scope.launch {
                                try {
                                    contactDiscoveryDiagnostics = withContext(Dispatchers.IO) {
                                        chatStore.profileAvatarContactDiscoveryDiagnostics(
                                            ownerIdentityRef.orEmpty(),
                                            account.id
                                        )
                                    }
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (exception: Exception) {
                                    contactDiagnosticError = exception.message
                                        ?: "No se pudo consultar la detección de contactos."
                                } finally {
                                    loadingContactDiagnostics = false
                                }
                            }
                        }
                    }
                ) {
                    if (loadingContactDiagnostics) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(
                        if (contactDiscoveryDiagnostics == null) {
                            "Ver diagnóstico de detección"
                        } else {
                            "Ocultar diagnóstico de detección"
                        }
                    )
                }
                contactDiagnosticError?.let { message ->
                    Text(
                        message,
                        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                contactDiscoveryDiagnostics?.let { diagnostics ->
                    val matchedIdentityRefs = diagnostics.mapNotNull {
                        it.contactIdentityRef
                    }.toSet()
                    val noContactMapping = diagnostics.count {
                        it.contactIdentityRef == null
                    }
                    val noProfileEntry = diagnostics.count {
                        it.contactIdentityRef != null && !it.profileContactExists
                    }
                    val registeredProfileRefs = diagnostics
                        .filter { it.profileContactExists }
                        .mapNotNull { it.contactIdentityRef }
                        .toSet()
                    val orphanProfileContacts = profileContacts.filter {
                        it.identityRef !in matchedIdentityRefs
                    }
                    Card(
                        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp)
                    ) {
                        Column(
                            Modifier.fillMaxWidth().padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                "Resultado interno de detección",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                "Identidad propia: ${ownerIdentityRef ?: "no disponible"}"
                            )
                            Text("Chats directos revisados: ${diagnostics.size}")
                            Text(
                                "Con identidad en contacts: " +
                                    "${diagnostics.count { it.contactIdentityRef != null }}"
                            )
                            Text("Sin identidad asociada: $noContactMapping")
                            Text("Sin registro en profile_avatar_contacts: $noProfileEntry")
                            Text("Identidades registradas para compartir: ${registeredProfileRefs.size}")
                            Text("Registros sin chat directo coincidente: ${orphanProfileContacts.size}")
                            if (diagnostics.isEmpty()) {
                                Text(
                                    "No se encontraron conversaciones directas para esta cuenta.",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            } else {
                                diagnostics.forEachIndexed { index, diagnostic ->
                                    HorizontalDivider(Modifier.padding(vertical = 4.dp))
                                    Text(
                                        "${index + 1}. ${diagnostic.conversationTitle}",
                                        fontWeight = FontWeight.Medium
                                    )
                                    Text("conversation_id=${diagnostic.conversationId}")
                                    Text("server_origin=${diagnostic.serverOrigin}")
                                    Text(
                                        "remote_user_id=${diagnostic.remoteUserId ?: "null"}; " +
                                            "peer_identity_id=${diagnostic.peerIdentityId ?: "null"}"
                                    )
                                    Text(
                                        "contacts: ${diagnostic.contactDisplayName ?: "sin coincidencia"}; " +
                                            "identity_ref=${diagnostic.contactIdentityRef ?: "null"}"
                                    )
                                    Text(
                                        "profile_avatar_contacts: " +
                                            if (!diagnostic.profileContactExists) {
                                                "no existe"
                                            } else {
                                                "existe; seleccionado=${diagnostic.allowed}"
                                            }
                                    )
                                }
                            }
                            if (orphanProfileContacts.isNotEmpty()) {
                                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                                Text("Registros de perfil sin chat directo:")
                                orphanProfileContacts.forEach { contact ->
                                    Text(
                                        "${contact.displayName}: identity_ref=${contact.identityRef}; " +
                                            "server_origin=${contact.serverOrigin}"
                                    )
                                }
                            }
                            OutlinedButton(
                                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                                onClick = {
                                    clipboardManager.setText(
                                        AnnotatedString(
                                            buildProfileContactDiscoveryReport(
                                                ownerIdentityRef,
                                                diagnostics,
                                                profileContacts
                                            )
                                        )
                                    )
                                    Toast.makeText(
                                        context,
                                        "Diagnóstico copiado al portapapeles",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            ) {
                                Text("Copiar diagnóstico al portapapeles")
                            }
                        }
                    }
                }
                Button(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 6.dp),
                    enabled = sharingEnabled && profileContacts.any { it.allowed },
                    onClick = {
                        profileUpdateRequested = true
                        onResendProfileAvatarUpdate()
                    }
                ) {
                    Text("Reenviar actualización ahora")
                }
                if (profileUpdateRequested) {
                    Text(
                        "Intento iniciado. Copia el diagnóstico para revisar los estados que responda Realtime.",
                        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (sharingEnabled && profileUpdateRequested) {
                    OutlinedButton(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp),
                        onClick = {
                            scope.launch {
                                val diagnostic = withContext(Dispatchers.IO) {
                                    onCopyProfileAvatarDiagnostic(account.id, ownerIdentityRef)
                                }
                                clipboardManager.setText(AnnotatedString(diagnostic))
                                Toast.makeText(
                                    context,
                                    "Diagnóstico de foto copiado",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    ) {
                        Text("Copiar detalles de actualización")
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

private fun buildProfileContactDiscoveryReport(
    ownerIdentityRef: String?,
    diagnostics: List<ProfileAvatarContactDiscoveryDiagnostic>,
    profileContacts: List<ProfileAvatarContact>
): String {
    val matchedIdentityRefs = diagnostics.mapNotNull {
        it.contactIdentityRef
    }.toSet()
    val noContactMapping = diagnostics.count { it.contactIdentityRef == null }
    val noProfileEntry = diagnostics.count {
        it.contactIdentityRef != null && !it.profileContactExists
    }
    val registeredProfileRefs = diagnostics
        .filter { it.profileContactExists }
        .mapNotNull { it.contactIdentityRef }
        .toSet()
    val orphanProfileContacts = profileContacts.filter {
        it.identityRef !in matchedIdentityRefs
    }

    return buildString {
        appendLine("JChat - diagnóstico de detección de contactos")
        appendLine("owner_identity_ref=${ownerIdentityRef ?: "no disponible"}")
        appendLine("direct_chats=${diagnostics.size}")
        appendLine("chats_without_contact_identity=$noContactMapping")
        appendLine("chats_without_profile_contact=$noProfileEntry")
        appendLine("registered_profile_identities=${registeredProfileRefs.size}")
        appendLine("profile_contacts_without_direct_chat=${orphanProfileContacts.size}")
        diagnostics.forEachIndexed { index, diagnostic ->
            appendLine()
            appendLine("chat_${index + 1}:")
            appendLine("conversation_id=${diagnostic.conversationId}")
            appendLine("title=${diagnostic.conversationTitle}")
            appendLine("server_origin=${diagnostic.serverOrigin}")
            appendLine("remote_user_id=${diagnostic.remoteUserId ?: "null"}")
            appendLine("peer_identity_id=${diagnostic.peerIdentityId ?: "null"}")
            appendLine("contact_display_name=${diagnostic.contactDisplayName ?: "null"}")
            appendLine("contact_identity_ref=${diagnostic.contactIdentityRef ?: "null"}")
            appendLine("profile_contact_exists=${diagnostic.profileContactExists}")
            appendLine("profile_contact_allowed=${diagnostic.allowed ?: "unknown"}")
        }
        if (orphanProfileContacts.isNotEmpty()) {
            appendLine()
            appendLine("profile_contacts_without_direct_chat_details:")
            orphanProfileContacts.forEach { contact ->
                appendLine(
                    "${contact.displayName} | identity_ref=${contact.identityRef} | " +
                        "server_origin=${contact.serverOrigin} | allowed=${contact.allowed}"
                )
            }
        }
    }
}

@Composable
internal fun CallScreen(
    route: String,
    callManager: CallManager,
    answerRequested: Boolean = false,
    onBack: () -> Unit
) {
    val videoCall = route.startsWith("video:")
    val incoming = route.startsWith("call:incoming-")
    val conversationId = route.substringAfter(':').takeUnless { it.startsWith("incoming-") }.orEmpty()
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    var closeWhenTerminationCompletes by remember { mutableStateOf(false) }
    val copyCallDiagnostic = {
        clipboardManager.setText(
            AnnotatedString(callManager.diagnosticReport())
        )
        Toast.makeText(
            context,
            "Diagnóstico de llamada copiado",
            Toast.LENGTH_SHORT
        ).show()
    }
    val callState by callManager.state.collectAsState()
    LaunchedEffect(callState?.callId, callState?.status) {
        if (closeWhenTerminationCompletes && callState?.status == CallUiStatus.ENDED) {
            onBack()
        }
    }
    var microphonePermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
        )
    }
    var permissionError by remember { mutableStateOf<String?>(null) }
    var autoAnswerHandled by remember(callState?.callId) { mutableStateOf(false) }
    val microphonePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        microphonePermission = granted
        if (granted) {
            permissionError = null
            callManager.recordClientDiagnostic(
                "microphone_permission",
                "granted=true"
            )
            if (incoming) callManager.acceptIncoming()
            else callManager.startOutgoing(conversationId)
        } else {
            permissionError = "Se necesita permiso de micrófono para realizar la llamada."
            callManager.recordClientDiagnostic(
                "microphone_permission",
                "granted=false"
            )
            if (incoming) callManager.rejectIncoming()
        }
    }
    LaunchedEffect(conversationId, incoming, videoCall) {
        if (!videoCall && !incoming && callState == null) {
            if (microphonePermission) {
                callManager.startOutgoing(conversationId)
            } else {
                microphonePermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
    }
    LaunchedEffect(
        incoming,
        answerRequested,
        callState?.callId,
        callState?.status,
        microphonePermission
    ) {
        if (
            incoming &&
            answerRequested &&
            !autoAnswerHandled &&
            callState?.status == CallUiStatus.INCOMING_RINGING
        ) {
            autoAnswerHandled = true
            if (microphonePermission) callManager.acceptIncoming()
            else microphonePermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    Column(
        Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        MaterialSymbol(
            "arrow_back",
            Modifier.align(Alignment.Start).clickable {
                if (
                    videoCall ||
                    callState == null ||
                    callState?.status in setOf(
                        CallUiStatus.ENDED,
                        CallUiStatus.END_CONFIRMATION_FAILED,
                        CallUiStatus.FAILED
                    )
                ) {
                    onBack()
                } else {
                    closeWhenTerminationCompletes = true
                    callManager.endCall()
                }
            }.padding(12.dp),
            color = MaterialTheme.colorScheme.primary
        )
        MaterialSymbol(
            if (videoCall) "videocam" else "call",
            Modifier.padding(top = 48.dp),
            size = 48.sp,
            color = MaterialTheme.colorScheme.primary
        )
        Text(
            when {
                videoCall -> "Las videollamadas aún no están disponibles."
                callState != null -> callState?.message.orEmpty()
                incoming -> "Llamada entrante"
                else -> "Llamada de voz"
            },
            Modifier.padding(horizontal = 12.dp, vertical = 20.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.titleMedium
        )
        permissionError?.let {
            Text(
                it,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium
            )
        }
        when {
            videoCall -> Unit
            incoming && callState == null -> {
                Text("La invitación ya no está disponible.")
                Button(onClick = onBack) { Text("Cerrar") }
            }
            incoming && callState?.status == CallUiStatus.INCOMING_RINGING -> {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        Button(
                            onClick = callManager::rejectIncoming,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = androidx.compose.ui.graphics.Color(0xFFD32F2F)
                            ),
                            modifier = Modifier.height(56.dp).widthIn(min = 140.dp)
                        ) {
                            Text("Rechazar")
                        }
                        Button(
                            onClick = {
                                if (microphonePermission) callManager.acceptIncoming()
                                else microphonePermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = androidx.compose.ui.graphics.Color(0xFF2E7D32)
                            ),
                            modifier = Modifier.height(56.dp).widthIn(min = 140.dp)
                        ) {
                            Text("Responder")
                        }
                    }
                    TextButton(onClick = copyCallDiagnostic) {
                        Text("Copiar diagnóstico del dispositivo")
                    }
                }
            }
            callState?.status == CallUiStatus.ENDING -> {
                CircularProgressIndicator(
                    modifier = Modifier.padding(top = 24.dp),
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    "Esperando confirmación del otro dispositivo…",
                    modifier = Modifier.padding(top = 12.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            callState?.status == CallUiStatus.END_CONFIRMATION_FAILED -> {
                Text(
                    "No se confirmó que el otro dispositivo dejó de sonar.",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium
                )
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    TextButton(onClick = copyCallDiagnostic) {
                        Text("Copiar diagnóstico detallado")
                    }
                    TextButton(onClick = onBack) { Text("Cerrar") }
                }
            }
            callState?.status in setOf(CallUiStatus.ENDED, CallUiStatus.FAILED) -> {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (callState?.status == CallUiStatus.FAILED) {
                        TextButton(onClick = copyCallDiagnostic) {
                            Text("Copiar diagnóstico")
                        }
                    }
                    TextButton(onClick = onBack) { Text("Cerrar") }
                    if (!incoming) {
                        Button(onClick = {
                            callManager.recordClientDiagnostic(
                                "call_retry_requested",
                                "previousStatus=${callState?.status?.name ?: "(none)"}"
                            )
                            callManager.startOutgoing(conversationId)
                        }) {
                            Text("Llamar de nuevo")
                        }
                    }
                }
            }
            callState?.status == null -> {
                CircularProgressIndicator(
                    modifier = Modifier.padding(top = 24.dp),
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    "Iniciando llamada…",
                    modifier = Modifier.padding(top = 12.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            else -> {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(onClick = callManager::toggleMicrophone) {
                        Text(if (callState?.microphoneMuted == true) "Activar micrófono" else "Silenciar")
                    }
                    Button(onClick = callManager::toggleSpeaker) {
                        Text(if (callState?.speakerEnabled == true) "Auricular" else "Altavoz")
                    }
                }
                Button(
                    onClick = {
                        closeWhenTerminationCompletes = true
                        callManager.endCall()
                    },
                    modifier = Modifier.padding(top = 20.dp).height(56.dp).widthIn(min = 180.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = androidx.compose.ui.graphics.Color(0xFFD32F2F)
                    )
                ) {
                    Text(if (incoming) "Finalizar llamada" else "Colgar")
                }
            }
        }
    }
}
