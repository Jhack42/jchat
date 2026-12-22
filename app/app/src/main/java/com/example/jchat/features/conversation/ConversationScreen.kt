package com.example.jchat.features.conversation

import android.graphics.BitmapFactory
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.PickVisualMediaRequest
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.example.jchat.JChatApplication
import com.example.jchat.core.navigation.AppViewModel
import com.example.jchat.core.ui.MaterialSymbol
import com.example.jchat.data.media.LocalProfilePhotoStore
import com.example.jchat.features.CachedProfileAvatar
import com.example.jchat.data.local.LocalMessage
import com.example.jchat.data.local.LocalFileTransfer
import com.example.jchat.data.local.LocalCallLog
import com.example.jchat.data.local.AudioTransferMode
import com.example.jchat.data.local.LocalSticker
import com.example.jchat.data.local.LocalGif
import com.example.jchat.data.local.MessageEncryptionMode
import com.example.jchat.data.local.ChatMessagePayload
import com.example.jchat.data.local.VideoCompressionMode
import com.example.jchat.data.media.ImageAttachmentProcessor
import com.example.jchat.data.media.StickerImageProcessor
import com.example.jchat.data.media.GifImageProcessor
import com.example.jchat.data.media.FileTransferFiles
import com.example.jchat.data.settings.DevelopmentModeSettings
import kotlinx.coroutines.delay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date
import android.widget.Toast

@Composable
fun ConversationScreen(
    id: String,
    viewModel: AppViewModel,
    serverOrigin: String,
    onBack: () -> Unit,
    onOpenInfo: () -> Unit,
    developmentSettings: DevelopmentModeSettings,
    onOpenMedia: () -> Unit,
    onManageStorage: () -> Unit,
    onStartCall: (video: Boolean) -> Unit,
    mediaPickerTab: Int,
    onMediaPickerTabChange: (Int) -> Unit,
    profilePhotoStore: LocalProfilePhotoStore? = null,
    profilePhotoRefreshKey: Int = 0
) {
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    val messages by viewModel.messages.collectAsState()
    val callLogs by viewModel.callLogs.collectAsState()
    val conversations by viewModel.conversations.collectAsState()
    val fileTransfers by viewModel.fileTransfers.collectAsState()
    val fileTransferProgress by viewModel.fileTransferProgress.collectAsState()
    val conversationTimeline = remember(messages, fileTransfers, callLogs) {
        buildList<ConversationTimelineEntry> {
            fileTransfers.forEach { add(ConversationTimelineEntry.Transfer(it)) }
            messages.forEach { add(ConversationTimelineEntry.Message(it)) }
            callLogs.forEach { add(ConversationTimelineEntry.CallLog(it)) }
        }.sortedWith(
            compareBy<ConversationTimelineEntry> { it.timestamp }
                .thenBy { it.priority }
        )
    }
    val messageSendError by viewModel.messageSendError.collectAsState()
    val messageDeletionError by viewModel.messageDeletionError.collectAsState()
    val localStickers by viewModel.localStickers.collectAsState()
    val stickerLibraryError by viewModel.stickerLibraryError.collectAsState()
    val localGifs by viewModel.localGifs.collectAsState()
    val gifLibraryError by viewModel.gifLibraryError.collectAsState()
    val conversation = conversations.firstOrNull { it.id == id }
    val title = conversation?.title ?: "Conversación"
    var draft by remember(id) { mutableStateOf("") }
    var stickerPreparationError by remember(id) { mutableStateOf<String?>(null) }
    var gifPreparationError by remember(id) { mutableStateOf<String?>(null) }
    var preparingImage by remember(id) { mutableStateOf(false) }
    var selectedMessageIds by remember(id) { mutableStateOf<Set<String>>(emptySet()) }
    var mediaViewerSession by remember(id) {
        mutableStateOf<ConversationMediaViewerSession?>(null)
    }
    var showBulkDeleteDialog by remember(id) { mutableStateOf(false) }
    var deletingSelectedMessages by remember(id) { mutableStateOf(false) }
    var messageDeleteActionError by remember(id) { mutableStateOf<String?>(null) }
    var menuExpanded by remember(id) { mutableStateOf(false) }
    var attachmentPanelOpen by remember(id) { mutableStateOf(false) }
    var pendingVideoUri by remember(id) { mutableStateOf<Uri?>(null) }
    var pendingAudioUri by remember(id) { mutableStateOf<Uri?>(null) }
    var selectedMediaUris by remember(id) { mutableStateOf<List<Uri>>(emptyList()) }
    var mediaCaption by remember(id) { mutableStateOf("") }
    var mediaSendError by remember(id) { mutableStateOf<String?>(null) }
    var sendingSelectedMedia by remember(id) { mutableStateOf(false) }
    var compressSelectedVideos by remember(id) { mutableStateOf(false) }
    var stickerPanelOpen by remember(id) { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val onVideoSelected: (Uri) -> Unit = { uri ->
        val mode = conversations.firstOrNull { it.id == id }?.videoCompressionMode
            ?: VideoCompressionMode.ORIGINAL
        if (mode == VideoCompressionMode.ASK) {
            pendingVideoUri = uri
        } else {
            viewModel.sendFileTransfer(context, id, uri)
        }
    }
    val handleDocumentSelected: (Uri, Boolean) -> Unit = { uri, requireMp3 ->
        scope.launch {
            try {
                val metadata = withContext(Dispatchers.IO) {
                    viewModel.inspectMp3(context, uri)
                }
                if (metadata != null) {
                    val mode = conversations.firstOrNull { it.id == id }?.audioTransferMode
                        ?: AudioTransferMode.ORIGINAL
                    if (mode == AudioTransferMode.ASK) {
                        pendingAudioUri = uri
                    } else {
                        viewModel.sendMp3Transfer(
                            context,
                            id,
                            uri,
                            zipAudio = mode == AudioTransferMode.ZIP
                        )
                    }
                } else if (requireMp3) {
                    error("Selecciona un archivo MP3 válido (audio/mpeg).")
                } else if (withContext(Dispatchers.IO) {
                        FileTransferFiles.isVideo(context.contentResolver, uri)
                    }
                ) {
                    onVideoSelected(uri)
                } else {
                    viewModel.sendFileTransfer(context, id, uri)
                }
            } catch (exception: Exception) {
                viewModel.reportFileSendError(
                    message = exception.message ?: "No se pudo validar el archivo seleccionado.",
                    conversationId = id,
                    uri = uri,
                    exception = exception
                )
            }
        }
    }
    val mediaPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(maxItems = 10)
    ) { uris ->
        if (uris.isNotEmpty()) {
            selectedMediaUris = uris
            mediaCaption = ""
            mediaSendError = null
            compressSelectedVideos =
                conversations.firstOrNull { it.id == id }?.videoCompressionMode ==
                    VideoCompressionMode.COMPRESS
        }
    }
    val filePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) handleDocumentSelected(uri, false)
    }
    val audioPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) handleDocumentSelected(uri, true)
    }
    val sendSelectedMedia: () -> Unit = {
        if (!sendingSelectedMedia) {
            scope.launch {
                sendingSelectedMedia = true
                mediaSendError = null
                try {
                    val selected = selectedMediaUris.toList()
                    selected.forEach { uri ->
                        val isVideo = withContext(Dispatchers.IO) {
                            FileTransferFiles.isVideo(context.contentResolver, uri)
                        }
                        val job = if (isVideo) {
                            val mode = conversations.firstOrNull { it.id == id }?.videoCompressionMode
                                ?: VideoCompressionMode.ORIGINAL
                            viewModel.sendFileTransfer(
                                context,
                                id,
                                uri,
                                compressVideo = mode == VideoCompressionMode.ASK &&
                                    compressSelectedVideos
                            )
                        } else {
                            val jpeg = withContext(Dispatchers.IO) {
                                ImageAttachmentProcessor.compressJpeg(context.contentResolver, uri)
                            }
                            viewModel.sendImage(id, jpeg)
                        }
                        requireNotNull(job) { "No se pudo iniciar el envío del adjunto." }.join()
                        viewModel.messageSendError.value?.let { error(it) }
                        selectedMediaUris = selectedMediaUris.filterNot { it == uri }
                    }
                    val caption = mediaCaption.trim()
                    if (caption.isNotEmpty()) {
                        requireNotNull(viewModel.sendMessage(id, caption)) {
                            "No se pudo enviar el comentario."
                        }.join()
                        viewModel.messageSendError.value?.let { error(it) }
                        mediaCaption = ""
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (exception: Exception) {
                    mediaSendError =
                        exception.message ?: "No se pudieron enviar los adjuntos seleccionados."
                } finally {
                    sendingSelectedMedia = false
                }
            }
        }
    }
    val stickerImagePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                preparingImage = true
                stickerPreparationError = null
                try {
                    val sticker = withContext(Dispatchers.IO) {
                        StickerImageProcessor.createPng(context.contentResolver, uri)
                    }
                    viewModel.saveSticker(id, sticker)
                } catch (exception: CancellationException) {
                    throw exception
                } catch (exception: Exception) {
                    stickerPreparationError =
                        exception.message ?: "No se pudo preparar el sticker."
                } finally {
                    preparingImage = false
                }
            }
        }
    }
    val gifPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                preparingImage = true
                gifPreparationError = null
                try {
                    val gif = withContext(Dispatchers.IO) {
                        GifImageProcessor.readGif(context.contentResolver, uri)
                    }
                    viewModel.saveGif(id, gif)
                } catch (exception: CancellationException) {
                    throw exception
                } catch (exception: Exception) {
                    gifPreparationError = exception.message ?: "No se pudo preparar el GIF."
                } finally {
                    preparingImage = false
                }
            }
        }
    }
    LaunchedEffect(id) {
        viewModel.loadMessages(id)
        viewModel.loadCallLogs(id)
        viewModel.loadFileTransfers(id)
        viewModel.loadStickers(id)
        viewModel.loadGifs(id)
    }
    LaunchedEffect(conversationTimeline.size, id) {
        if (conversationTimeline.isNotEmpty()) {
            listState.animateScrollToItem(conversationTimeline.lastIndex)
        }
        viewModel.markVisibleMessagesRead(context, serverOrigin, id)
    }

    LaunchedEffect(messages, id) {
        val selectableIds = messages.filterNot { it.isDeletedForEveryone }.map { it.id }.toSet()
        selectedMessageIds = selectedMessageIds.intersect(selectableIds)
    }

    val showDevelopmentTools = developmentSettings.enabled
    val selectedMessages = messages.filter { it.id in selectedMessageIds }
    val now = System.currentTimeMillis()
    val canDeleteSelectedForEveryone =
        selectedMessages.isNotEmpty() &&
            selectedMessages.size == selectedMessageIds.size &&
            selectedMessages.all { message ->
                message.isMine &&
                    !message.isDeletedForEveryone &&
                    now >= message.clientCreatedAt &&
                    now - message.clientCreatedAt <= 60L * 60L * 60L * 1_000L
            }
    val deleteSelectedMessages: (Boolean) -> Unit = { forEveryone ->
        val requestedIds = selectedMessageIds.toList()
        showBulkDeleteDialog = false
        if (requestedIds.isNotEmpty() && !deletingSelectedMessages) {
            scope.launch {
                deletingSelectedMessages = true
                val deletedIds = mutableSetOf<String>()
                val errors = mutableListOf<String>()
                try {
                    requestedIds.forEach { messageId ->
                        try {
                            if (forEveryone) {
                                viewModel.deleteMessageForEveryone(id, messageId)
                            } else {
                                viewModel.deleteMessageLocally(id, messageId)
                            }
                            deletedIds += messageId
                        } catch (exception: CancellationException) {
                            throw exception
                        } catch (exception: Exception) {
                            errors += exception.message
                                ?: "No se pudo procesar un mensaje seleccionado."
                        }
                    }
                    selectedMessageIds = selectedMessageIds - deletedIds
                    messageDeleteActionError = if (errors.isEmpty()) {
                        null
                    } else {
                        "Se procesaron ${deletedIds.size} de ${requestedIds.size}; " +
                            "fallaron ${errors.size}. ${errors.first()}"
                    }
                    if (errors.isEmpty()) {
                        val result = if (forEveryone) {
                            "Se enviaron ${deletedIds.size} solicitudes de eliminación."
                        } else {
                            "Se eliminaron ${deletedIds.size} mensajes de este dispositivo."
                        }
                        Toast.makeText(context, result, Toast.LENGTH_SHORT).show()
                    }
                } finally {
                    deletingSelectedMessages = false
                }
            }
        }
    }
    val openMediaViewer: (String) -> Unit = { selectedItemId ->
        val mediaItems = buildConversationMediaContents(
            messages = messages,
            transfers = fileTransfers,
            isVideoAvailable = { viewModel.videoFileFor(it) != null }
        )
        mediaViewerSession = conversationMediaViewerSession(mediaItems, selectedItemId)
    }
    val copySelectedMessages = {
        val selectedText = messages
            .filter { it.id in selectedMessageIds }
            .sortedBy { it.createdAt }
            .joinToString("\n") { message ->
                when (message.plaintext) {
                    ChatMessagePayload.IMAGE_PLACEHOLDER -> "[Imagen]"
                    ChatMessagePayload.STICKER_PLACEHOLDER -> "[Sticker]"
                    ChatMessagePayload.GIF_PLACEHOLDER -> "[GIF]"
                    else -> message.plaintext
                }
            }
        if (selectedText.isNotBlank()) {
            clipboardManager.setText(AnnotatedString(selectedText))
            Toast.makeText(context, "Mensajes copiados", Toast.LENGTH_SHORT).show()
        }
    }
    BackHandler(enabled = selectedMessageIds.isNotEmpty()) {
        selectedMessageIds = emptySet()
    }
    Column(
        Modifier.fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .imePadding()
    ) {
        if (selectedMessageIds.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainer)
                    .padding(horizontal = 4.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = { selectedMessageIds = emptySet() },
                    modifier = Modifier.semantics {
                        contentDescription = "Cancelar selección de mensajes"
                    }
                ) {
                    MaterialSymbol("arrow_back", color = MaterialTheme.colorScheme.primary)
                }
                Text(
                    selectedMessageIds.size.toString(),
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleLarge
                )
                IconButton(
                    onClick = copySelectedMessages,
                    modifier = Modifier.semantics {
                        contentDescription = "Copiar mensajes seleccionados"
                    }
                ) {
                    MaterialSymbol("content_copy", color = MaterialTheme.colorScheme.primary)
                }
                IconButton(
                    onClick = { showBulkDeleteDialog = true },
                    enabled = !deletingSelectedMessages,
                    modifier = Modifier.semantics {
                        contentDescription = "Eliminar mensajes seleccionados"
                    }
                ) {
                    MaterialSymbol("delete", color = MaterialTheme.colorScheme.error)
                }
            }
        }
        if (selectedMessageIds.isEmpty()) {
            Row(
                Modifier.fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainer)
                    .padding(horizontal = 4.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onBack
                ) {
                    MaterialSymbol("arrow_back", color = MaterialTheme.colorScheme.primary)
                }
                Row(
                    Modifier.weight(1f).clickable(onClick = onOpenInfo).padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CachedProfileAvatar(
                        serverOrigin = serverOrigin,
                        remoteUserId = if (conversation?.group == false) {
                            conversation.remoteUserId
                        } else {
                            null
                        },
                        displayName = title,
                        photoStore = profilePhotoStore,
                        refreshKey = profilePhotoRefreshKey,
                        size = 42
                    )
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text(
                            title,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            "Toca aquí para ver la información",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                    }
                }
                IconButton(
                    onClick = { onStartCall(true) },
                    modifier = Modifier.semantics { contentDescription = "Videollamada" }
                ) {
                    MaterialSymbol("videocam", color = MaterialTheme.colorScheme.primary)
                }
                IconButton(
                    onClick = { onStartCall(false) },
                    modifier = Modifier.semantics { contentDescription = "Llamada de voz" }
                ) {
                    MaterialSymbol("call", color = MaterialTheme.colorScheme.primary)
                }
                Box {
                    IconButton(
                        onClick = { menuExpanded = true },
                        modifier = Modifier.semantics {
                            contentDescription = "Más opciones del chat"
                        }
                    ) {
                        MaterialSymbol("more_vert", color = MaterialTheme.colorScheme.primary)
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("Información del chat") },
                            onClick = {
                                menuExpanded = false
                                onOpenInfo()
                            }
                        )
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
                                onManageStorage()
                            }
                        )
                    }
                }
            }
        }
        androidx.compose.material3.HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            state = listState,
            verticalArrangement = Arrangement.spacedBy(6.dp),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                horizontal = 8.dp,
                vertical = 14.dp
            )
        ) {
            items(conversationTimeline, key = { it.key }) { entry ->
                when (entry) {
                    is ConversationTimelineEntry.Transfer -> {
                        val transfer = entry.transfer
                        if (transfer.isMp3Audio) {
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = if (transfer.direction == "SEND") {
                                    Arrangement.End
                                } else {
                                    Arrangement.Start
                                }
                            ) {
                                AudioTransferCard(
                                    transfer = transfer,
                                    acknowledgedChunks =
                                        fileTransferProgress[transfer.transferId] ?: 0,
                                    viewModel = viewModel
                                )
                            }
                        } else {
                            FileTransferRow(
                                transfer = transfer,
                                acknowledgedChunks = fileTransferProgress[transfer.transferId] ?: 0,
                                viewModel = viewModel,
                                onCancel = { viewModel.cancelFileTransfer(transfer) },
                                onResume = { viewModel.resumeFileTransfer(transfer) },
                                onOpen = {
                                    if (transfer.mimeType.startsWith("video/")) {
                                        openMediaViewer(transfer.transferId)
                                    } else {
                                        viewModel.openReceivedFile(context, transfer)
                                    }
                                }
                            )
                        }
                    }
                    is ConversationTimelineEntry.Message -> {
                        val message = entry.message
                        MessageRow(
                            message = message,
                            viewModel = viewModel,
                            isSelected = message.id in selectedMessageIds,
                            showCopyButton = showDevelopmentTools &&
                                developmentSettings.showMessageCopy,
                            showEncryptionStatus = showDevelopmentTools &&
                                developmentSettings.showEncryptionStatus,
                            onClick = {
                                if (selectedMessageIds.isNotEmpty()) {
                                    selectedMessageIds = if (message.id in selectedMessageIds) {
                                        selectedMessageIds - message.id
                                    } else {
                                        selectedMessageIds + message.id
                                    }
                                } else if (isViewableVisualMessage(message)) {
                                    openMediaViewer(message.id)
                                }
                            },
                            onLongPress = {
                                if (conversations.firstOrNull { conversation ->
                                        conversation.id == id
                                    }?.group == false
                                ) {
                                    messageDeleteActionError = null
                                    selectedMessageIds = selectedMessageIds + message.id
                                }
                            }
                        )
                    }
                    is ConversationTimelineEntry.CallLog -> {
                        CallLogRow(
                            callLog = entry.callLog,
                            onCallBack = { onStartCall(false) }
                        )
                    }
                }
            }
        }
        messageSendError?.let { error ->
            Text(
                error,
                Modifier.padding(horizontal = 16.dp),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall
            )
        }
        (messageDeleteActionError ?: messageDeletionError)?.let { error ->
            Text(
                error,
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall
            )
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(28.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 3.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.Bottom
                ) {
                    IconButton(
                        onClick = {
                            stickerPanelOpen = true
                        },
                        enabled = !preparingImage,
                        modifier = Modifier.semantics {
                            contentDescription = "Abrir emojis, GIF y stickers"
                        }
                    ) {
                        MaterialSymbol(
                            "mood",
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    BasicTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        modifier = Modifier.weight(1f)
                            .heightIn(min = 48.dp, max = 120.dp)
                            .padding(horizontal = 8.dp, vertical = 14.dp),
                        textStyle = MaterialTheme.typography.bodyLarge.copy(
                            color = MaterialTheme.colorScheme.onSurface
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        maxLines = 5,
                        decorationBox = { innerTextField ->
                            Box(contentAlignment = Alignment.CenterStart) {
                                if (draft.isEmpty()) {
                                    Text(
                                        "Mensaje",
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        style = MaterialTheme.typography.bodyLarge
                                    )
                                }
                                innerTextField()
                            }
                        }
                    )
                    IconButton(
                        onClick = { attachmentPanelOpen = true },
                        enabled = !preparingImage,
                        modifier = Modifier.semantics {
                            contentDescription = "Adjuntar archivo"
                        }
                    ) {
                        if (preparingImage) {
                            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        } else {
                            MaterialSymbol(
                                "attach_file",
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.width(8.dp))
            FilledIconButton(
                onClick = {
                    viewModel.sendMessage(id, draft)
                    draft = ""
                },
                enabled = draft.isNotBlank(),
                modifier = Modifier.size(52.dp).semantics {
                    contentDescription = if (draft.isBlank()) {
                        "Mensajes de voz aún no disponibles"
                    } else {
                        "Enviar mensaje"
                    }
                },
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = Color(0xFF25D366),
                    contentColor = Color.White,
                    disabledContainerColor = Color(0xFF25D366).copy(alpha = 0.55f),
                    disabledContentColor = Color.White.copy(alpha = 0.75f)
                )
            ) {
                MaterialSymbol(if (draft.isBlank()) "mic" else "send", color = Color.White)
            }
        }
    }
    val selectedVideoCompressionMode = conversations.firstOrNull { it.id == id }?.videoCompressionMode
        ?: VideoCompressionMode.ORIGINAL
    if (selectedMediaUris.isNotEmpty() || mediaCaption.isNotEmpty() || sendingSelectedMedia) {
        MediaSendComposerSheet(
            context = context,
            mediaUris = selectedMediaUris,
            caption = mediaCaption,
            error = mediaSendError,
            sending = sendingSelectedMedia,
            videoCompressionMode = selectedVideoCompressionMode,
            compressVideos = compressSelectedVideos,
            onCaptionChange = { mediaCaption = it },
            onCompressVideosChange = { compressSelectedVideos = it },
            onRemoveMedia = { uri ->
                selectedMediaUris = selectedMediaUris.filterNot { it == uri }
            },
            onDismiss = {
                if (!sendingSelectedMedia) {
                    selectedMediaUris = emptyList()
                    mediaCaption = ""
                    mediaSendError = null
                }
            },
            onSend = sendSelectedMedia
        )
    }
    if (attachmentPanelOpen) {
        AttachmentPickerSheet(
            onDismiss = { attachmentPanelOpen = false },
            onOpenGallery = {
                attachmentPanelOpen = false
                mediaPicker.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                )
            },
            onOpenFiles = {
                attachmentPanelOpen = false
                filePicker.launch(arrayOf("*/*"))
            },
            onOpenAudio = {
                attachmentPanelOpen = false
                audioPicker.launch(arrayOf("audio/mpeg", "audio/*"))
            }
        )
    }
    pendingVideoUri?.let { uri ->
        AlertDialog(
            onDismissRequest = { pendingVideoUri = null },
            title = { Text("Enviar video") },
            text = { Text("¿Enviar el video original o comprimirlo antes de enviarlo?") },
            confirmButton = {
                TextButton(onClick = {
                    pendingVideoUri = null
                    viewModel.sendFileTransfer(context, id, uri)
                }) { Text("Enviar original") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        pendingVideoUri = null
                        viewModel.sendFileTransfer(context, id, uri, compressVideo = true)
                    }) { Text("Comprimir") }
                    TextButton(onClick = { pendingVideoUri = null }) { Text("Cancelar") }
                }
            }
        )
    }
    pendingAudioUri?.let { uri ->
        AlertDialog(
            onDismissRequest = { pendingAudioUri = null },
            title = { Text("Enviar MP3") },
            text = {
                Text(
                    "Puedes enviar el MP3 original o incluirlo en un ZIP. ZIP conserva el audio " +
                        "sin recodificar y normalmente no reduce mucho su tamaño."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingAudioUri = null
                    viewModel.sendMp3Transfer(context, id, uri, zipAudio = false)
                }) { Text("Enviar original") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        pendingAudioUri = null
                        viewModel.sendMp3Transfer(context, id, uri, zipAudio = true)
                    }) { Text("Empaquetar ZIP") }
                    TextButton(onClick = { pendingAudioUri = null }) { Text("Cancelar") }
                }
            }
        )
    }
    if (stickerPanelOpen) {
        StickerPickerSheet(
            onDismiss = { stickerPanelOpen = false },
            selectedTab = mediaPickerTab,
            onTabSelected = onMediaPickerTabChange,
            onEmojiSelected = { emoji -> draft += emoji },
            stickers = localStickers,
            stickerError = stickerPreparationError ?: stickerLibraryError,
            gifs = localGifs,
            gifError = gifPreparationError ?: gifLibraryError,
            onImportSticker = {
                stickerPreparationError = null
                stickerImagePicker.launch("image/*")
            },
            onImportGif = {
                gifPreparationError = null
                gifPicker.launch("image/gif")
            },
            loadSticker = { stickerId ->
                viewModel.loadStickerAsset(id, stickerId)
            },
            loadGif = { gifId ->
                viewModel.loadGifAsset(id, gifId)
            },
            onStickerSelected = { sticker ->
                stickerPanelOpen = false
                viewModel.sendSticker(id, sticker.id)
            },
            onGifSelected = { gif ->
                stickerPanelOpen = false
                viewModel.sendGif(id, gif.id)
            }
        )
    }
    if (showBulkDeleteDialog && selectedMessageIds.isNotEmpty()) {
        DeleteSelectedMessagesDialog(
            count = selectedMessageIds.size,
            canDeleteForEveryone = canDeleteSelectedForEveryone,
            onDismiss = { showBulkDeleteDialog = false },
            onDeleteForMe = { deleteSelectedMessages(false) },
            onDeleteForEveryone = { deleteSelectedMessages(true) }
        )
    }
    mediaViewerSession?.let { session ->
        ConversationMediaViewer(
            session = session,
            conversationTitle = title,
            viewModel = viewModel,
            onDismiss = { mediaViewerSession = null }
        )
    }
}

@Composable
private fun DeleteSelectedMessagesDialog(
    count: Int,
    canDeleteForEveryone: Boolean,
    onDismiss: () -> Unit,
    onDeleteForMe: () -> Unit,
    onDeleteForEveryone: () -> Unit
) {
    val actionColor = Color(0xFF25D366)
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        title = {
            Text(
                "¿Eliminar $count ${if (count == 1) "mensaje" else "mensajes"}?",
                style = MaterialTheme.typography.titleMedium
            )
        },
        text = {
            Column(
                Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.End
            ) {
                Text(
                    "Eliminar para mí solo quita los mensajes de este dispositivo.",
                    Modifier.fillMaxWidth(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (canDeleteForEveryone) {
                    TextButton(onClick = onDeleteForEveryone) {
                        Text("Eliminar para todos", color = actionColor)
                    }
                }
                TextButton(onClick = onDeleteForMe) {
                    Text("Eliminar para mí", color = actionColor)
                }
                TextButton(onClick = onDismiss) {
                    Text("Cancelar", color = actionColor)
                }
            }
        },
        confirmButton = {}
    )
}

@Composable
private fun CallLogRow(
    callLog: LocalCallLog,
    onCallBack: () -> Unit
) {
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Start
    ) {
        Column(Modifier.widthIn(max = 340.dp)) {
            Surface(
                modifier = Modifier.fillMaxWidth().clickable(onClick = onCallBack),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh
            ) {
                Row(
                    Modifier.padding(horizontal = 14.dp, vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.errorContainer
                    ) {
                        MaterialSymbol(
                            "call_missed",
                            Modifier.padding(9.dp),
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                    Column(
                        Modifier.weight(1f).padding(start = 11.dp)
                    ) {
                        Text(
                            "Llamada perdida",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            "Toca para volver a llamar.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text(
                        DateFormat.getTimeInstance(DateFormat.SHORT)
                            .format(Date(callLog.createdAt)),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            TextButton(
                onClick = {
                    clipboardManager.setText(AnnotatedString(callLog.diagnostic))
                    Toast.makeText(
                        context,
                        "Diagnóstico del dispositivo B copiado",
                        Toast.LENGTH_SHORT
                    ).show()
                },
                modifier = Modifier.align(Alignment.End)
            ) {
                MaterialSymbol("content_copy", color = MaterialTheme.colorScheme.primary)
                Text("Copiar diagnóstico")
            }
        }
    }
}

@Composable
@OptIn(ExperimentalFoundationApi::class)
private fun MessageRow(
    message: LocalMessage,
    viewModel: AppViewModel,
    isSelected: Boolean,
    showCopyButton: Boolean,
    showEncryptionStatus: Boolean,
    onClick: () -> Unit,
    onLongPress: () -> Unit
) {
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val bubbleColor = when {
        message.isMine && isDark -> Color(0xFF005C4B)
        message.isMine -> Color(0xFFD9FDD3)
        isDark -> Color(0xFF202C33)
        else -> Color.White
    }
    val bubbleContentColor = if (isDark) Color(0xFFE9EDEF) else Color(0xFF111B21)
    val imageBitmap by produceState<ImageBitmap?>(null, message.id, message.plaintext) {
        if (message.plaintext == ChatMessagePayload.IMAGE_PLACEHOLDER) {
            val bytes = viewModel.loadImageAttachment(message.id)
            value = withContext(Dispatchers.IO) {
                bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }
            }
        }
    }
    val stickerBitmap by produceState<ImageBitmap?>(null, message.id, message.plaintext) {
        if (message.plaintext == ChatMessagePayload.STICKER_PLACEHOLDER) {
            val bytes = viewModel.loadStickerAttachment(message.id)
            value = withContext(Dispatchers.IO) {
                bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }
            }
        }
    }
    val gifBytes by produceState<ByteArray?>(null, message.id, message.plaintext) {
        if (message.plaintext == ChatMessagePayload.GIF_PLACEHOLDER) {
            value = viewModel.loadGifAttachment(message.id)
        }
    }
    val gifImageLoader = remember(context) {
        (context.applicationContext as JChatApplication).gifImageLoader
    }
    var diagnosticCopied by remember(message.id) { mutableStateOf(false) }
    LaunchedEffect(diagnosticCopied) {
        if (diagnosticCopied) {
            delay(1_500)
            diagnosticCopied = false
        }
    }
    Row(
        Modifier.fillMaxWidth()
            .background(
                if (isSelected) Color(0xFF25D366).copy(alpha = 0.16f) else Color.Transparent
            )
            .padding(horizontal = 4.dp),
        horizontalArrangement = if (message.isMine) Arrangement.End else Arrangement.Start
    ) {
        Column(
            Modifier.background(
                bubbleColor,
                RoundedCornerShape(
                    topStart = 18.dp,
                    topEnd = 18.dp,
                    bottomEnd = if (message.isMine) 5.dp else 18.dp,
                    bottomStart = if (message.isMine) 18.dp else 5.dp
                )
            ).widthIn(max = 340.dp)
                .combinedClickable(
                    enabled = !message.isDeletedForEveryone,
                    onClick = onClick,
                    onLongClick = onLongPress
                )
                .padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            if (message.isDeletedForEveryone) {
                Text(
                    "Este mensaje fue eliminado",
                    style = MaterialTheme.typography.bodyMedium,
                    color = bubbleContentColor.copy(alpha = 0.78f)
                )
            } else if (message.plaintext == ChatMessagePayload.IMAGE_PLACEHOLDER) {
                if (imageBitmap == null) {
                    Text(
                        "No se pudo cargar la imagen",
                        style = MaterialTheme.typography.bodyMedium,
                        color = bubbleContentColor
                    )
                } else {
                    Image(
                        bitmap = imageBitmap!!,
                        contentDescription = "Imagen adjunta",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .width(240.dp)
                            .heightIn(max = 300.dp)
                            .clip(RoundedCornerShape(12.dp))
                    )
                }
            } else if (message.plaintext == ChatMessagePayload.STICKER_PLACEHOLDER) {
                if (stickerBitmap == null) {
                    Text(
                        "No se pudo cargar el sticker",
                        style = MaterialTheme.typography.bodyMedium,
                        color = bubbleContentColor
                    )
                } else {
                    Image(
                        bitmap = stickerBitmap!!,
                        contentDescription = "Sticker",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.size(200.dp)
                    )
                }
            } else if (message.plaintext == ChatMessagePayload.GIF_PLACEHOLDER) {
                if (gifBytes == null) {
                    Text(
                        "No se pudo cargar el GIF",
                        style = MaterialTheme.typography.bodyMedium,
                        color = bubbleContentColor
                    )
                } else {
                    AsyncImage(
                        model = gifBytes,
                        imageLoader = gifImageLoader,
                        contentDescription = "GIF animado",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .width(240.dp)
                            .heightIn(max = 300.dp)
                            .clip(RoundedCornerShape(12.dp))
                    )
                }
            } else {
                Text(
                    message.plaintext,
                    style = MaterialTheme.typography.bodyLarge,
                    color = bubbleContentColor
                )
            }
            if (showEncryptionStatus) {
                Text(
                    when (message.encryptionMode) {
                        MessageEncryptionMode.E2EE -> "Modo de cifrado registrado: E2EE"
                        MessageEncryptionMode.PLAINTEXT -> "Modo de cifrado registrado: sin E2EE"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = bubbleContentColor.copy(alpha = 0.72f)
                )
            }
            Row(
                Modifier.align(Alignment.End),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(message.createdAt)),
                    style = MaterialTheme.typography.labelSmall,
                    color = bubbleContentColor.copy(alpha = 0.68f)
                )
                if (message.isMine) {
                    Spacer(Modifier.width(4.dp))
                    MaterialSymbol(
                        deliveryIcon(message.deliveryState),
                        size = 16.sp,
                        color = if (message.readAt != null) Color(0xFF53BDEB)
                        else bubbleContentColor.copy(alpha = 0.62f)
                    )
                }
                if (showCopyButton) {
                    IconButton(
                        onClick = {
                            clipboardManager.setText(
                                AnnotatedString(
                                    message.deliveryDiagnostic
                                        ?: "message_id=${message.id}\nstate=${message.deliveryState}\n" +
                                        "detail=No hay diagnóstico de entrega disponible."
                                )
                            )
                            diagnosticCopied = true
                        },
                        modifier = Modifier.size(28.dp).semantics {
                            contentDescription = if (diagnosticCopied) {
                                "Detalles del mensaje copiados"
                            } else {
                                "Copiar detalles internos del mensaje"
                            }
                        }
                    ) {
                        MaterialSymbol(
                            if (diagnosticCopied) "check" else "content_copy",
                            size = 16.sp,
                            color = bubbleContentColor.copy(alpha = 0.72f)
                        )
                    }
                }
            }
        }
    }
}

private fun deliveryIcon(state: String): String = when (state) {
    "PENDING", "SENDING", "QUEUED" -> "schedule"
    "SENT" -> "check"
    "DELIVERED" -> "done_all"
    else -> "error"
}

private sealed interface ConversationTimelineEntry {
    val timestamp: Long
    val key: String
    val priority: Int

    data class Transfer(val transfer: LocalFileTransfer) : ConversationTimelineEntry {
        override val timestamp = transfer.createdAt
        override val key = "transfer-${transfer.transferId}"
        override val priority = 0
    }

    data class Message(val message: LocalMessage) : ConversationTimelineEntry {
        override val timestamp = message.clientCreatedAt.takeIf { it > 0 } ?: message.createdAt
        override val key = "message-${message.id}"
        override val priority = 1
    }

    data class CallLog(val callLog: LocalCallLog) : ConversationTimelineEntry {
        override val timestamp = callLog.createdAt
        override val key = "call-${callLog.callId}"
        override val priority = 1
    }
}

private data class AttachmentOption(
    val title: String,
    val icon: String,
    val color: Long,
    val available: Boolean = false
)

@Composable
private fun FileTransferRow(
    transfer: LocalFileTransfer,
    acknowledgedChunks: Int,
    viewModel: AppViewModel,
    onCancel: () -> Unit,
    onResume: () -> Unit,
    onOpen: () -> Unit
) {
    val progress = if (transfer.totalChunks <= 0) 0f
        else (acknowledgedChunks.toFloat() / transfer.totalChunks).coerceIn(0f, 1f)
    val thumbnail by produceState<ImageBitmap?>(
        null,
        transfer.transferId,
        transfer.state,
        transfer.direction
    ) {
        value = viewModel.loadFileTransferThumbnail(transfer)?.asImageBitmap()
    }
    val isVideo = transfer.mimeType.startsWith("video/")
    val canOpen = remember(
        transfer.transferId,
        transfer.state,
        transfer.direction,
        transfer.mimeType
    ) {
        transfer.state == "COMPLETE" &&
            if (isVideo) viewModel.videoFileFor(transfer) != null
            else transfer.direction == "RECEIVE"
    }
    Row(
        Modifier.fillMaxWidth().padding(vertical = 3.dp),
        horizontalArrangement = if (transfer.direction == "SEND") {
            Arrangement.End
        } else {
            Arrangement.Start
        }
    ) {
        Surface(
            Modifier.widthIn(max = 360.dp),
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh
        ) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                if (isVideo) {
                    Box(
                        Modifier.fillMaxWidth().heightIn(min = 176.dp, max = 176.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                            .clickable(
                                enabled = canOpen,
                                onClick = onOpen
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        if (thumbnail != null) {
                            Image(
                                bitmap = thumbnail!!,
                                contentDescription = "Vista previa de ${transfer.fileName}",
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop
                            )
                        } else {
                            MaterialSymbol(
                                "videocam",
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (transfer.direction == "RECEIVE" && transfer.state == "COMPLETE") {
                            MaterialSymbol(
                                "play_circle",
                                color = Color.White
                            )
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    MaterialSymbol(
                        when {
                            transfer.state == "PENDING" -> "schedule"
                            isVideo -> "videocam"
                            transfer.mimeType.startsWith("image/") -> "image"
                            else -> "description"
                        },
                        Modifier.padding(end = 10.dp),
                        color = MaterialTheme.colorScheme.primary
                    )
                    Column(Modifier.weight(1f)) {
                        Text(transfer.fileName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            "${transfer.mimeType} · ${formatTransferSize(transfer.fileSize)} · " +
                                "${transferStateLabel(transfer.state)} · " +
                                "$acknowledgedChunks/${transfer.totalChunks}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (transfer.state in setOf("PENDING", "FAILED", "ERROR")) {
                        TextButton(onClick = onResume) { Text("Reanudar") }
                    }
                    if (transfer.direction == "RECEIVE" && transfer.state == "COMPLETE") {
                        TextButton(onClick = onOpen) { Text("Abrir") }
                    }
                    if (transfer.state !in setOf("COMPLETE", "CANCELLED", "ERROR")) {
                        TextButton(onClick = onCancel) { Text("Cancelar") }
                    }
                }
                androidx.compose.material3.LinearProgressIndicator(
                    progress = { if (transfer.state == "COMPLETE") 1f else progress },
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
                )
            }
        }
    }
}

internal fun formatTransferSize(bytes: Long): String = when {
    bytes >= 1024L * 1024 * 1024 -> "%.2f GiB".format(bytes / (1024.0 * 1024 * 1024))
    bytes >= 1024L * 1024 -> "%.1f MiB".format(bytes / (1024.0 * 1024))
    bytes >= 1024 -> "%.1f KiB".format(bytes / 1024.0)
    else -> "$bytes B"
}

internal fun transferStateLabel(state: String): String = when (state) {
    "PENDING" -> "Esperando destinatario"
    "OFFERED" -> "Oferta enviada"
    "RECEIVING" -> "Recibiendo"
    "SENDING" -> "Enviando"
    "WAITING_COMPLETION" -> "Verificando recepción"
    "COMPLETE" -> "Completado"
    "CANCELLED" -> "Cancelado"
    "ERROR" -> "Error"
    "EXPIRED" -> "Expirado"
    else -> state.lowercase()
}

private val attachmentOptions = listOf(
    AttachmentOption("Galería", "image", 0xFF168AFF, available = true),
    AttachmentOption("Audio", "headphones", 0xFF00A8E8, available = true),
    AttachmentOption("Cámara", "camera_alt", 0xFFEF278A),
    AttachmentOption("Ubicación", "location_on", 0xFF00C99A),
    AttachmentOption("Contacto", "person", 0xFF00A8E8),
    AttachmentOption("Documento", "description", 0xFF8757F5, available = true),
    AttachmentOption("Encuesta", "poll", 0xFFFFB627),
    AttachmentOption("Evento", "event", 0xFFEF278A),
    AttachmentOption("Imágenes IA", "auto_awesome", 0xFF168AFF)
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MediaSendComposerSheet(
    context: Context,
    mediaUris: List<Uri>,
    caption: String,
    error: String?,
    sending: Boolean,
    videoCompressionMode: VideoCompressionMode,
    compressVideos: Boolean,
    onCaptionChange: (String) -> Unit,
    onCompressVideosChange: (Boolean) -> Unit,
    onRemoveMedia: (Uri) -> Unit,
    onDismiss: () -> Unit,
    onSend: () -> Unit
) {
    val videoCount = mediaUris.count { FileTransferFiles.isVideo(context.contentResolver, it) }
    val imageCount = mediaUris.size - videoCount
    val selectionSummary = buildList {
        if (imageCount > 0) add("$imageCount ${if (imageCount == 1) "foto" else "fotos"}")
        if (videoCount > 0) add("$videoCount ${if (videoCount == 1) "video" else "videos"}")
    }.joinToString(" · ")

    ModalBottomSheet(
        onDismissRequest = { if (!sending) onDismiss() },
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            Modifier.fillMaxWidth().imePadding().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                "Enviar medios",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                selectionSummary.ifBlank { "Comentario" },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (mediaUris.isNotEmpty()) {
                LazyRow(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 88.dp, max = 104.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(mediaUris, key = Uri::toString) { uri ->
                        val isVideo = FileTransferFiles.isVideo(context.contentResolver, uri)
                        Box(
                            Modifier.size(88.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant)
                        ) {
                            if (isVideo) {
                                Box(
                                    Modifier.fillMaxSize(),
                                    contentAlignment = Alignment.Center
                                ) {
                                    MaterialSymbol(
                                        "videocam",
                                        size = 34.sp,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            } else {
                                AsyncImage(
                                    model = uri,
                                    contentDescription = "Imagen seleccionada",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                            FilledIconButton(
                                onClick = { onRemoveMedia(uri) },
                                enabled = !sending,
                                modifier = Modifier.align(Alignment.TopEnd).size(28.dp),
                                colors = IconButtonDefaults.filledIconButtonColors(
                                    containerColor = Color.Black.copy(alpha = 0.62f),
                                    contentColor = Color.White
                                )
                            ) {
                                MaterialSymbol("close", size = 16.sp, color = Color.White)
                            }
                        }
                    }
                }
            }
            OutlinedTextField(
                value = caption,
                onValueChange = onCaptionChange,
                enabled = !sending,
                label = { Text("Añade un comentario...") },
                modifier = Modifier.fillMaxWidth(),
                maxLines = 3
            )
            if (videoCount > 0) {
                when (videoCompressionMode) {
                    VideoCompressionMode.ORIGINAL ->
                        Text("Los videos se enviarán en su formato original.")
                    VideoCompressionMode.COMPRESS ->
                        Text("Los videos se comprimirán antes de enviarse.")
                    VideoCompressionMode.ASK ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Videos:")
                            TextButton(
                                enabled = !sending,
                                onClick = { onCompressVideosChange(false) }
                            ) {
                                if (!compressVideos) {
                                    MaterialSymbol("check", size = 16.sp)
                                    Spacer(Modifier.width(4.dp))
                                }
                                Text("Original")
                            }
                            TextButton(
                                enabled = !sending,
                                onClick = { onCompressVideosChange(true) }
                            ) {
                                if (compressVideos) {
                                    MaterialSymbol("check", size = 16.sp)
                                    Spacer(Modifier.width(4.dp))
                                }
                                Text("Comprimir")
                            }
                        }
                }
            }
            error?.let {
                Text(
                    it,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall
                )
            }
            Button(
                onClick = onSend,
                enabled = !sending && (mediaUris.isNotEmpty() || caption.isNotBlank()),
                modifier = Modifier.fillMaxWidth()
            ) {
                if (sending) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp
                    )
                } else {
                    MaterialSymbol("send", size = 20.sp)
                }
                Text(
                    if (sending) "Preparando y enviando..." else if (mediaUris.isEmpty()) {
                        "Enviar comentario"
                    } else {
                        "Enviar (${mediaUris.size})"
                    },
                    Modifier.padding(start = 8.dp)
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AttachmentPickerSheet(
    onDismiss: () -> Unit,
    onOpenGallery: () -> Unit,
    onOpenFiles: () -> Unit,
    onOpenAudio: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text(
                "Adjuntar",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                "Comparte contenido en esta conversación",
                Modifier.padding(top = 4.dp, bottom = 12.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            LazyVerticalGrid(
                columns = GridCells.Fixed(4),
                modifier = Modifier.fillMaxWidth().heightIn(max = 300.dp),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                items(attachmentOptions, key = { it.title }) { option ->
                    val accent = Color(option.color)
                    Column(
                        Modifier.fillMaxWidth()
                            .clickable(enabled = option.available) {
                                if (option.available) {
                                    if (option.title == "Galería") onOpenGallery()
                                    else if (option.title == "Audio") onOpenAudio()
                                    else if (option.title == "Documento") onOpenFiles()
                                }
                            }
                            .padding(vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Box(
                            Modifier.size(58.dp)
                                .clip(RoundedCornerShape(24.dp))
                                .background(accent.copy(alpha = if (option.available) 0.16f else 0.08f)),
                            contentAlignment = Alignment.Center
                        ) {
                            MaterialSymbol(
                                option.icon,
                                size = 27.sp,
                                color = accent.copy(alpha = if (option.available) 1f else 0.48f)
                            )
                        }
                        Text(
                            option.title,
                            Modifier.padding(top = 6.dp),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (!option.available) {
                            Text(
                                "Próximamente",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StickerPickerSheet(
    onDismiss: () -> Unit,
    selectedTab: Int,
    onTabSelected: (Int) -> Unit,
    onEmojiSelected: (String) -> Unit,
    stickers: List<LocalSticker>,
    stickerError: String?,
    gifs: List<LocalGif>,
    gifError: String?,
    onImportSticker: () -> Unit,
    onImportGif: () -> Unit,
    onStickerSelected: (LocalSticker) -> Unit,
    onGifSelected: (LocalGif) -> Unit,
    loadSticker: suspend (String) -> ByteArray?,
    loadGif: suspend (String) -> ByteArray?
) {
    var searchExpanded by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    val visibleEmojis = remember(searchQuery) {
        emojiOptions.filter { searchQuery.isBlank() || it.contains(searchQuery) }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            Modifier.fillMaxWidth()
                .heightIn(min = 420.dp, max = 560.dp)
                .padding(horizontal = 12.dp)
        ) {
            Row(
                Modifier.fillMaxWidth().padding(bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = {
                        searchExpanded = !searchExpanded
                        if (!searchExpanded) searchQuery = ""
                    },
                    modifier = Modifier.semantics {
                        contentDescription = if (searchExpanded) {
                            "Cerrar búsqueda de emojis"
                        } else {
                            "Buscar emojis"
                        }
                    }
                ) {
                    MaterialSymbol("search", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Surface(
                    modifier = Modifier.weight(1f),
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh
                ) {
                    Row(Modifier.padding(2.dp)) {
                        listOf("mood", "GIF", "sticker").forEachIndexed { index, label ->
                            val selected = selectedTab == index
                            Surface(
                                modifier = Modifier.weight(1f)
                                    .clip(CircleShape)
                                    .clickable { onTabSelected(index) },
                                shape = CircleShape,
                                color = if (selected) {
                                    MaterialTheme.colorScheme.secondaryContainer
                                } else {
                                    Color.Transparent
                                }
                            ) {
                                Box(
                                    Modifier.fillMaxWidth().padding(vertical = 10.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (label == "GIF") {
                                        Text(
                                            "GIF",
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = FontWeight.Bold,
                                            color = if (selected) {
                                                MaterialTheme.colorScheme.onSecondaryContainer
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            }
                                        )
                                    } else {
                                        MaterialSymbol(
                                            label,
                                            size = 23.sp,
                                            color = if (selected) {
                                                MaterialTheme.colorScheme.onSecondaryContainer
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (searchExpanded && selectedTab == 0) {
                BasicTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    modifier = Modifier.fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 8.dp),
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(
                        color = MaterialTheme.colorScheme.onSurface
                    ),
                    decorationBox = { innerTextField ->
                        Box {
                            if (searchQuery.isEmpty()) {
                                Text(
                                    "Buscar emoji",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodyLarge
                                )
                            }
                            innerTextField()
                        }
                    }
                )
            }
            when (selectedTab) {
                0 -> LazyVerticalGrid(
                    columns = GridCells.Fixed(8),
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        top = 8.dp,
                        bottom = 20.dp
                    ),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    items(visibleEmojis) { emoji ->
                        Box(
                            Modifier.fillMaxWidth()
                                .size(42.dp)
                                .clickable { onEmojiSelected(emoji) },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(emoji, fontSize = 28.sp)
                        }
                    }
                }
                1 -> Column(Modifier.fillMaxWidth().weight(1f)) {
                    TextButton(
                        onClick = onImportGif,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        MaterialSymbol("add", size = 20.sp)
                        Text("Agregar GIF", Modifier.padding(start = 6.dp))
                    }
                    gifError?.let { error ->
                        Text(
                            error,
                            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    if (gifs.isEmpty()) {
                        Box(
                            Modifier.fillMaxWidth().weight(1f),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                "Importa un GIF de tu dispositivo para enviarlo.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else {
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(3),
                            modifier = Modifier.fillMaxWidth().weight(1f),
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                                vertical = 8.dp
                            ),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(gifs, key = { it.id }) { gif ->
                                LocalGifItem(
                                    gif = gif,
                                    loadGif = loadGif,
                                    onClick = { onGifSelected(gif) }
                                )
                            }
                        }
                    }
                }
                2 -> Column(Modifier.fillMaxWidth().weight(1f)) {
                    TextButton(
                        onClick = onImportSticker,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        MaterialSymbol("add", size = 20.sp)
                        Text("Agregar sticker", Modifier.padding(start = 6.dp))
                    }
                    stickerError?.let { error ->
                        Text(
                            error,
                            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    if (stickers.isEmpty()) {
                        Box(
                            Modifier.fillMaxWidth().weight(1f),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                "Agrega una imagen para crear tu primer sticker.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else {
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(4),
                            modifier = Modifier.fillMaxWidth().weight(1f),
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                                vertical = 8.dp
                            ),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(stickers, key = { it.id }) { sticker ->
                                LocalStickerItem(
                                    sticker = sticker,
                                    loadSticker = loadSticker,
                                    onClick = { onStickerSelected(sticker) }
                                )
                            }
                        }
                    }
                }
                else -> Unit
            }
        }
    }
}

@Composable
private fun LocalStickerItem(
    sticker: LocalSticker,
    loadSticker: suspend (String) -> ByteArray?,
    onClick: () -> Unit
) {
    var loadFailed by remember(sticker.id) { mutableStateOf(false) }
    val bitmap by produceState<ImageBitmap?>(null, sticker.id) {
        val bytes = loadSticker(sticker.id)
        value = withContext(Dispatchers.IO) {
            bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }
        }
        loadFailed = value == null
    }
    Box(
        Modifier.fillMaxWidth()
            .heightIn(min = 76.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(enabled = bitmap != null, onClick = onClick)
            .semantics { contentDescription = "Enviar sticker" },
        contentAlignment = Alignment.Center
    ) {
        if (bitmap == null && !loadFailed) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        } else if (bitmap == null) {
            MaterialSymbol(
                "broken_image",
                color = MaterialTheme.colorScheme.error
            )
        } else {
            Image(
                bitmap = bitmap!!,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.size(72.dp).padding(5.dp)
            )
        }
    }
}

@Composable
private fun LocalGifItem(
    gif: LocalGif,
    loadGif: suspend (String) -> ByteArray?,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    val imageLoader = remember(context) {
        (context.applicationContext as JChatApplication).gifImageLoader
    }
    var loadFailed by remember(gif.id) { mutableStateOf(false) }
    val bytes by produceState<ByteArray?>(null, gif.id) {
        value = loadGif(gif.id)
        loadFailed = value == null
    }
    Box(
        Modifier.fillMaxWidth()
            .size(88.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        if (bytes == null) {
            Text(
                if (loadFailed) "No disponible" else "Cargando",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            AsyncImage(
                model = bytes,
                imageLoader = imageLoader,
                contentDescription = "GIF",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

private val emojiOptions = """
    😀 😃 😄 😁 😆 😅 😂 🤣 🥲 ☺️ 😊 😇 🙂 🙃 😉 😌 😍 🥰 😘 😗 😙 😚
    😋 😛 😝 😜 🤪 🤨 🧐 🤓 😎 🥸 🤩 🥳 😏 😒 😞 😔 😟 😕 🙁 ☹️ 😣
    😖 😫 😩 🥺 😢 😭 😤 😠 😡 🤬 🤯 😳 🥵 🥶 😱 😨 😰 😥 😓 🤗 🤔
    🫣 🤭 🫢 🫡 🤫 🫠 🤥 😶 😶‍🌫️ 😐 😑 😬 🫨 🫥 😯 😦 😧 😮 😲 🥱
    😴 🤤 😪 😵 😵‍💫 🤐 🥴 🤢 🤮 🤧 😷 🤒 🤕 🤑 🤠 😈 👿 👹 👺 🤡
    💩 👻 💀 ☠️ 👽 👾 🤖 🎃 😺 😸 😹 😻 😼 😽 🙀 😿 😾
    👋 🤚 🖐️ ✋ 🖖 🫱 🫲 🫳 🫴 👌 🤌 🤏 ✌️ 🤞 🫰 🤟 🤘 🤙 👈 👉
    👆 🖕 👇 ☝️ 🫵 👍 👎 ✊ 👊 🤛 🤜 👏 🙌 🫶 👐 🤲 🤝 🙏 ✍️ 💅
    🤳 💪 🦾 🦿 🦵 🦶 👂 🦻 👃 🧠 🫀 🫁 🦷 🦴 👀 👁️ 👅 👄 🫦
    ❤️ 🩷 🧡 💛 💚 💙 🩵 💜 🤎 🖤 🩶 🤍 💔 ❤️‍🔥 ❤️‍🩹 💕 💞 💓 💗
    💖 💘 💝 💟 ❣️ 💌 💋 💯 💢 💥 💫 💦 💨 🕳️ 💬 🗨️ 🗯️ 💭 💤
    🐶 🐱 🐭 🐹 🐰 🦊 🐻 🐼 🐻‍❄️ 🐨 🐯 🦁 🐮 🐷 🐸 🐵 🙈 🙉 🙊
    🐒 🐔 🐧 🐦 🐤 🐣 🐥 🦆 🦅 🦉 🦇 🐺 🐗 🐴 🦄 🐝 🪱 🐛 🦋 🐌
    🐞 🐜 🪰 🪲 🪳 🦟 🦗 🕷️ 🕸️ 🦂 🐢 🐍 🦎 🦖 🦕 🐙 🦑 🦐 🦞 🦀
    🐡 🐠 🐟 🐬 🐳 🐋 🦈 🐊 🐅 🐆 🦓 🦍 🦧 🦣 🐘 🦛 🦏 🐪 🐫 🦒
    🐃 🐂 🐄 🐎 🐖 🐏 🐑 🦙 🐐 🦌 🐕 🐩 🦮 🐈 🐓 🦃 🦚 🦜 🦢 🦩
    🕊️ 🐇 🦝 🦨 🦡 🦫 🦦 🦥 🐁 🐀 🐿️ 🦔 🐾 🐉 🐲 🌵 🎄 🌲 🌳 🌴
    🌱 🌿 ☘️ 🍀 🎍 🪴 🌵 🌾 🌷 🌹 🥀 🌺 🌸 🌼 🌻 🌞 🌝 🌛 🌜 🌚
    🍏 🍎 🍐 🍊 🍋 🍌 🍉 🍇 🍓 🫐 🍈 🍒 🍑 🥭 🍍 🥥 🥝 🍅 🫒 🥑
    🍆 🥔 🥕 🌽 🌶️ 🫑 🥒 🥬 🥦 🧄 🧅 🍄 🥜 🌰 🍞 🥐 🥖 🫓 🥨 🥯
    🥞 🧇 🧀 🍖 🍗 🥩 🥓 🍔 🍟 🍕 🌭 🥪 🌮 🌯 🫔 🥙 🧆 🥚 🍳 🥘
    🍲 🥣 🥗 🍿 🧈 🧂 🥫 🍱 🍘 🍙 🍚 🍛 🍜 🍝 🍠 🍢 🍣 🍤 🍥 🥮
    🍡 🥟 🥠 🥡 🦪 🍦 🍧 🍨 🍩 🍪 🎂 🍰 🧁 🥧 🍫 🍬 🍭 🍮 🍯 🍼
    🥛 ☕ 🫖 🍵 🍶 🍾 🍷 🍸 🍹 🍺 🍻 🥂 🥃 🥤 🧋 🧃 🧉 🧊
    ⚽ 🏀 🏈 ⚾ 🥎 🎾 🏐 🏉 🥏 🎱 🪀 🏓 🏸 🏒 🏑 🥍 🏏 🪃 🥅 ⛳
    🏹 🎣 🤿 🥊 🥋 🎽 🛹 🛼 🛷 ⛸️ 🥌 🎿 ⛷️ 🏂 🪂 🏋️ 🤼 🤸 ⛹️ 🤺
    🏇 🧘 🏄 🏊 🤽 🚣 🧗 🚵 🚴 🏆 🥇 🥈 🥉 🏅 🎖️ 🏵️ 🎗️ 🎫 🎟️
    🎪 🤹 🎭 🩰 🎨 🎬 🎤 🎧 🎼 🎹 🥁 🪘 🎷 🎺 🪗 🎸 🪕 🎻 🎲 ♟️
    🎯 🎳 🎮 🎰 🧩 🎴 🃏 🀄 🎁 🎈 🎉 🎊 🎋 🎍 🎎 🎏 🎐 🎀 🎑 🧧
    🚗 🚕 🚙 🚌 🚎 🏎️ 🚓 🚑 🚒 🚐 🛻 🚚 🚛 🚜 🏍️ 🛵 🚲 🛴 🚏 🛣️
    🚦 🚥 🚧 ⚓ 🛟 ⛵ 🚤 🛳️ ⛴️ 🚢 ✈️ 🛩️ 🛫 🛬 🪂 💺 🚁 🚟 🚠 🚡
    🚀 🛸 🛰️ 🌍 🌎 🌏 🌐 🗺️ 🧭 🏔️ ⛰️ 🌋 🗻 🏕️ 🏖️ 🏜️ 🏝️ 🏞️
    🏟️ 🏛️ 🏗️ 🧱 🪨 🪵 🛖 🏘️ 🏚️ 🏠 🏡 🏢 🏣 🏤 🏥 🏦 🏨 🏩
    🏪 🏫 🏬 🏭 🏯 🏰 💒 🗼 🗽 ⛪ 🕌 🛕 🕍 ⛩️ 🕋 ⛲ ⛺ 🌁 🌃 🌄
    🌅 🌆 🌇 🌉 ♨️ 🎠 🛝 🎡 🎢 💈 🎪 🛎️ 🧳 ⌛ ⏳ ⌚ ⏰ ⏱️ ⏲️ 🕰️
    💎 🔇 🔈 🔉 🔊 📢 📣 📯 🔔 🔕 🎵 🎶 🏧 🚮 🚰 ♿ 🚹 🚺 🚻 🚼
    ⚠️ 🚸 ⛔ 🚫 🚳 🚭 🚯 🚱 🚷 📵 🔞 ☢️ ☣️ ⬆️ ↗️ ➡️ ↘️ ⬇️ ↙️
    ⬅️ ↖️ ↕️ ↔️ ↩️ ↪️ ⤴️ ⤵️ 🔃 🔄 🔙 🔚 🔛 🔜 🔝 🛐 ⚛️ 🕉️ ✡️
    ☸️ ☯️ ✝️ ☦️ ☪️ ☮️ 🕎 🔯 ♈ ♉ ♊ ♋ ♌ ♍ ♎ ♏ ♐ ♑ ♒ ♓
    🆔 ⚕️ ♾️ ⚖️ 🔱 ⚜️ 🔰 ⭕ ✅ ☑️ ✔️ ❌ ❎ ➕ ➖ ➗ ✖️ 💲 💱 ™️
    ©️ ®️ 〰️ ➰ ➿ 🔟 🔠 🔡 🔢 🔣 🔤 🅰️ 🅱️ 🆎 🅾️ 🆑 🆒 🆓 ℹ️
    🆕 🆖 🆗 🆘 🆙 🆚 🈁 🈂️ 🈷️ 🈶 🈯 🉐 🈹 🈚 🈲 🉑 🈸 🈴 🈳
    🈺 🈵 🔴 🟠 🟡 🟢 🔵 🟣 🟤 ⚫ ⚪ 🟥 🟧 🟨 🟩 🟦 🟪 🟫 ⬛ ⬜
    ◼️ ◻️ ◾ ◽ ▪️ ▫️ 🔶 🔷 🔸 🔹 🔺 🔻 💠 🔘 🔳 🔲 ⭐ 🌟 ✨ ⚡
    🔥 🌈 ☀️ 🌤️ ⛅ 🌥️ ☁️ 🌦️ 🌧️ ⛈️ 🌩️ 🌨️ ❄️ ☃️ ⛄ 🌬️ 💨 🌪️
    🌫️ 🌊 💧 ☔ ☂️ 🌂 ☂️
""".trimIndent().split(Regex("\\s+"))
