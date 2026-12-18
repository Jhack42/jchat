package com.example.jchat.features.conversation

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.jchat.core.navigation.AppViewModel
import com.example.jchat.core.ui.EmptyState
import com.example.jchat.core.ui.MaterialSymbol
import com.example.jchat.data.local.ChatMessagePayload
import com.example.jchat.data.local.LocalMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val mediaFilters = listOf(
    "Fotos" to "image",
    "Videos" to "videocam",
    "Audio" to "audio_file",
    "Documentos" to "description",
    "Enlaces" to "link"
)

@Composable
fun ConversationMediaScreen(
    id: String,
    viewModel: AppViewModel,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val messages by viewModel.messages.collectAsState()
    val transfers by viewModel.fileTransfers.collectAsState()
    val conversations by viewModel.conversations.collectAsState()
    var selectedFilter by remember(id) { mutableStateOf("Fotos") }
    var selectedAudioIds by remember(id) { mutableStateOf<Set<String>>(emptySet()) }
    var confirmAudioDeletion by remember(id) { mutableStateOf(false) }
    var mediaViewerSession by remember(id) {
        mutableStateOf<ConversationMediaViewerSession?>(null)
    }
    val conversationTitle = conversations.firstOrNull { it.id == id }?.title ?: "Conversación"
    val openMediaViewer: (String) -> Unit = { selectedItemId ->
        val mediaItems = buildConversationMediaContents(
            messages = messages,
            transfers = transfers,
            isVideoAvailable = { viewModel.videoFileFor(it) != null }
        )
        mediaViewerSession = conversationMediaViewerSession(mediaItems, selectedItemId)
    }
    val photos = messages
        .filter(::isViewableVisualMessage)
        .sortedByDescending { it.createdAt }
    val links = remember(messages) { conversationMessageLinks(messages) }
    val now = remember(messages) { System.currentTimeMillis() }
    val audioFiles = remember(transfers) {
        transfers.filter { it.isMp3Audio }.sortedByDescending { it.createdAt }
    }
    val audioStorageBytes = remember(audioFiles) {
        audioFiles.sumOf(viewModel::audioTransferDiskBytes)
    }

    LaunchedEffect(id) {
        viewModel.loadMessages(id)
        viewModel.loadFileTransfers(id)
    }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            androidx.compose.material3.IconButton(onClick = onBack) {
                MaterialSymbol("arrow_back", color = MaterialTheme.colorScheme.primary)
            }
            Text(
                "Todos los archivos",
                style = MaterialTheme.typography.titleLarge
            )
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(
                horizontal = 12.dp,
                vertical = 4.dp
            ),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            mediaFilters.forEach { (label, icon) ->
                FilterChip(
                    selected = selectedFilter == label,
                    onClick = { selectedFilter = label },
                    label = { Text(label) },
                    leadingIcon = { MaterialSymbol(icon, size = 18.sp) }
                )
            }
        }
        when (selectedFilter) {
            "Fotos" -> {
                if (photos.isEmpty()) {
                    EmptyState(
                        "Aún no hay fotos",
                        "Las imágenes compartidas en este chat aparecerán aquí."
                    )
                } else {
                    val sections = remember(photos, now) {
                        photos.groupBy { mediaSection(it.createdAt, now) }
                    }
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(3),
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 2.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        sections.forEach { (section, sectionPhotos) ->
                            item(
                                key = "section-$section",
                                span = { GridItemSpan(maxLineSpan) }
                            ) {
                                Text(
                                    section,
                                    Modifier.fillMaxWidth().padding(
                                        start = 14.dp,
                                        top = 14.dp,
                                        bottom = 8.dp
                                    ),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            items(sectionPhotos, key = { it.id }) { message ->
                                ConversationMediaThumbnail(
                                    message = message,
                                    viewModel = viewModel,
                                    modifier = Modifier.fillMaxWidth().aspectRatio(1f),
                                    onClick = { openMediaViewer(message.id) }
                                )
                            }
                        }
                    }
                }
            }
            "Enlaces" -> {
                if (links.isEmpty()) {
                    EmptyState(
                        "Aún no hay enlaces",
                        "Los enlaces compartidos en este chat aparecerán aquí."
                    )
                } else {
                    androidx.compose.foundation.lazy.LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp)
                    ) {
                        items(links) { link ->
                            Row(
                                Modifier.fillMaxWidth().padding(vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                MaterialSymbol(
                                    "link",
                                    Modifier.padding(end = 14.dp),
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    link,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                }
            }
            "Videos" -> FileTransferMediaList(
                transfers.filter {
                    it.state == "COMPLETE" &&
                        it.mimeType.startsWith("video/", ignoreCase = true) &&
                        viewModel.videoFileFor(it) != null
                },
                emptyTitle = "Aún no hay videos",
                emptyDescription = "Los videos recibidos aparecerán aquí.",
                onOpen = { openMediaViewer(it.transferId) }
            )
            "Audio" -> AudioGalleryList(
                files = audioFiles,
                storageBytes = audioStorageBytes,
                selectedIds = selectedAudioIds,
                viewModel = viewModel,
                onSelectionChange = { transferId, selected ->
                    selectedAudioIds = if (selected) {
                        selectedAudioIds + transferId
                    } else {
                        selectedAudioIds - transferId
                    }
                },
                onOpenConversation = onBack,
                onDeleteSelected = { confirmAudioDeletion = true }
            )
            else -> FileTransferMediaList(
                transfers.filter {
                    it.direction == "RECEIVE" && it.state == "COMPLETE" &&
                        !it.mimeType.startsWith("video/") && !it.isMp3Audio
                },
                emptyTitle = "Aún no hay documentos",
                emptyDescription = "Los documentos y otros archivos recibidos aparecerán aquí.",
                onOpen = { viewModel.openReceivedFile(context, it) }
            )
        }

    }
    if (confirmAudioDeletion) {
        val selected = audioFiles.filter { it.transferId in selectedAudioIds }
        AlertDialog(
            onDismissRequest = { confirmAudioDeletion = false },
            title = { Text("Eliminar copias locales") },
            text = {
                Text(
                    "Se eliminarán ${selected.size} archivo(s) de este dispositivo. " +
                        "No se borrarán las copias de otros participantes."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    selected.forEach { viewModel.deleteLocalFileTransfer(context, it) }
                    selectedAudioIds = emptySet()
                    confirmAudioDeletion = false
                }) { Text("Eliminar") }
            },
            dismissButton = {
                TextButton(onClick = { confirmAudioDeletion = false }) { Text("Cancelar") }
            }
        )
    }
    mediaViewerSession?.let { session ->
        ConversationMediaViewer(
            session = session,
            conversationTitle = conversationTitle,
            viewModel = viewModel,
            onDismiss = { mediaViewerSession = null }
        )
    }
}

@Composable
private fun AudioGalleryList(
    files: List<com.example.jchat.data.local.LocalFileTransfer>,
    storageBytes: Long,
    selectedIds: Set<String>,
    viewModel: AppViewModel,
    onSelectionChange: (String, Boolean) -> Unit,
    onOpenConversation: () -> Unit,
    onDeleteSelected: () -> Unit
) {
    if (files.isEmpty()) {
        EmptyState(
            "Aún no hay audios",
            "Los archivos MP3 enviados y recibidos aparecerán aquí."
        )
        return
    }
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "Almacenamiento: ${mediaFileSize(storageBytes)}",
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            TextButton(
                enabled = selectedIds.isNotEmpty(),
                onClick = onDeleteSelected
            ) {
                Text("Eliminar (${selectedIds.size})")
            }
        }
        androidx.compose.foundation.lazy.LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(files, key = { it.transferId }) { file ->
                val selectable = file.state in setOf(
                    "COMPLETE", "CANCELLED", "ERROR", "EXPIRED"
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = file.transferId in selectedIds,
                        enabled = selectable,
                        onCheckedChange = { onSelectionChange(file.transferId, it) }
                    )
                    Column(Modifier.weight(1f)) {
                        AudioTransferCard(
                            transfer = file,
                            acknowledgedChunks = file.totalChunks
                                .takeIf { file.state == "COMPLETE" }
                                ?: 0,
                            viewModel = viewModel,
                            modifier = Modifier.fillMaxWidth(),
                            onOpenConversation = onOpenConversation
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FileTransferMediaList(
    files: List<com.example.jchat.data.local.LocalFileTransfer>,
    emptyTitle: String,
    emptyDescription: String,
    onOpen: (com.example.jchat.data.local.LocalFileTransfer) -> Unit
) {
    if (files.isEmpty()) {
        EmptyState(emptyTitle, emptyDescription)
    } else {
        androidx.compose.foundation.lazy.LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp)
        ) {
            items(files, key = { it.transferId }) { file ->
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    MaterialSymbol(
                        if (file.mimeType.startsWith("video/")) "videocam" else "description",
                        Modifier.padding(end = 14.dp),
                        color = MaterialTheme.colorScheme.primary
                    )
                    Column {
                        Text(file.fileName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            "${file.mimeType} · ${mediaFileSize(file.fileSize)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    androidx.compose.material3.TextButton(onClick = { onOpen(file) }) {
                        Text("Abrir")
                    }
                }
            }
        }
    }
}

private fun mediaFileSize(bytes: Long): String = when {
    bytes >= 1024L * 1024 * 1024 -> "%.2f GiB".format(bytes / (1024.0 * 1024 * 1024))
    bytes >= 1024L * 1024 -> "%.1f MiB".format(bytes / (1024.0 * 1024))
    bytes >= 1024 -> "%.1f KiB".format(bytes / 1024.0)
    else -> "$bytes B"
}

@Composable
fun ConversationMediaPreview(
    messages: List<LocalMessage>,
    viewModel: AppViewModel,
    onOpenMedia: () -> Unit
) {
    val transfers by viewModel.fileTransfers.collectAsState()
    val photos = remember(messages) {
        messages.filter(::isViewableVisualMessage)
            .sortedByDescending { it.createdAt }
    }
    val previewPhotos = photos.take(4)
    val links = remember(messages) { conversationMessageLinks(messages) }
    val itemCount = photos.size + links.size + transfers.size

    Column {
        Row(
            Modifier.fillMaxWidth()
                .clickable(onClick = onOpenMedia)
                .padding(top = 20.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                Modifier.weight(1f)
            ) {
                Text(
                    "Archivos multimedia, enlaces y documentos",
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2
                )
                Text(
                    "$itemCount elementos",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            MaterialSymbol("chevron_right", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (previewPhotos.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                previewPhotos.forEach { message ->
                    ConversationMediaThumbnail(
                        message = message,
                        viewModel = viewModel,
                        modifier = Modifier.size(width = 112.dp, height = 100.dp)
                            .clip(RoundedCornerShape(10.dp))
                    )
                }
            }
        } else {
            Text(
                "Ver fotos, videos, enlaces y documentos compartidos",
                Modifier.padding(bottom = 8.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
fun ConversationMediaThumbnail(
    message: LocalMessage,
    viewModel: AppViewModel,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null
) {
    val bitmap by produceState<ImageBitmap?>(null, message.id) {
        val bytes = when (message.plaintext) {
            ChatMessagePayload.IMAGE_PLACEHOLDER -> viewModel.loadImageAttachment(message.id)
            ChatMessagePayload.STICKER_PLACEHOLDER -> viewModel.loadStickerAttachment(message.id)
            ChatMessagePayload.GIF_PLACEHOLDER -> viewModel.loadGifAttachment(message.id)
            else -> null
        }
        value = withContext(Dispatchers.IO) {
            bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }
        }
    }
    Box(
        modifier.clip(RoundedCornerShape(4.dp))
            .clickable(enabled = onClick != null) { onClick?.invoke() }
            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
        contentAlignment = Alignment.Center
    ) {
        if (bitmap == null) {
            MaterialSymbol(
                "image",
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            Image(
                bitmap = bitmap!!,
                contentDescription = "Imagen compartida",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

fun conversationMessageLinks(messages: List<LocalMessage>): List<String> =
    messages.flatMap { message ->
        MESSAGE_URL_PATTERN.findAll(message.plaintext)
            .map { it.value.trimEnd('.', ',', ')', ']') }
            .toList()
    }.distinct()

private fun mediaSection(createdAt: Long, now: Long): String {
    val age = (now - createdAt).coerceAtLeast(0)
    return when {
        age < DAY_IN_MILLIS -> "RECIENTES"
        age < WEEK_IN_MILLIS -> "ESTA SEMANA"
        age < MONTH_IN_MILLIS -> "ESTE MES"
        else -> "ANTERIORES"
    }
}

private const val DAY_IN_MILLIS = 24 * 60 * 60 * 1000L
private const val WEEK_IN_MILLIS = 7 * DAY_IN_MILLIS
private const val MONTH_IN_MILLIS = 30 * DAY_IN_MILLIS
private val MESSAGE_URL_PATTERN = Regex("https?://[^\\s]+", RegexOption.IGNORE_CASE)
