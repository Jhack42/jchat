package com.example.jchat.features.conversation

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil3.compose.AsyncImage
import com.example.jchat.JChatApplication
import com.example.jchat.core.navigation.AppViewModel
import com.example.jchat.core.ui.MaterialSymbol
import com.example.jchat.data.local.ChatMessagePayload
import com.example.jchat.data.local.LocalFileTransfer
import com.example.jchat.data.local.LocalMessage
import com.example.jchat.data.local.MessageOrderKey
import com.example.jchat.data.local.compareMessageOrderKeys
import com.example.jchat.data.local.messageOrderKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

internal sealed interface ConversationMediaContent {
    val id: String
    val orderKey: MessageOrderKey

    data class Image(
        val message: LocalMessage,
        val kind: VisualMediaKind
    ) : ConversationMediaContent {
        override val id: String get() = message.id
        override val orderKey: MessageOrderKey get() = message.messageOrderKey()
    }

    data class Video(val transfer: LocalFileTransfer) : ConversationMediaContent {
        override val id: String get() = transfer.transferId
        override val orderKey: MessageOrderKey
            get() = MessageOrderKey(
                clientCreatedAt = transfer.createdAt,
                senderIdentityRef = if (transfer.direction == "RECEIVE") {
                    transfer.remoteIdentityId
                } else {
                    "local"
                },
                senderDeviceId = transfer.remoteDeviceId
                    .takeIf { transfer.direction == "RECEIVE" },
                senderSequence = null,
                messageId = transfer.transferId
            )
    }
}

internal enum class VisualMediaKind {
    IMAGE,
    STICKER,
    GIF
}

internal data class ConversationMediaViewerSession(
    val items: List<ConversationMediaContent>,
    val initialItemId: String
)

internal fun buildConversationMediaContents(
    messages: List<LocalMessage>,
    transfers: List<LocalFileTransfer>,
    isVideoAvailable: (LocalFileTransfer) -> Boolean
): List<ConversationMediaContent> = buildList {
    messages.filterNot { it.isDeletedForEveryone }.forEach { message ->
        visualMediaKind(message)?.let { kind ->
            add(ConversationMediaContent.Image(message, kind))
        }
    }
    transfers.filter {
        it.state == "COMPLETE" &&
            it.mimeType.startsWith("video/", ignoreCase = true) &&
            isVideoAvailable(it)
    }.forEach { add(ConversationMediaContent.Video(it)) }
}.sortedWith { left, right -> compareMessageOrderKeys(left.orderKey, right.orderKey) }

internal fun isViewableVisualMessage(message: LocalMessage): Boolean =
    !message.isDeletedForEveryone && visualMediaKind(message) != null

private fun visualMediaKind(message: LocalMessage): VisualMediaKind? = when (message.plaintext) {
    ChatMessagePayload.IMAGE_PLACEHOLDER -> VisualMediaKind.IMAGE
    ChatMessagePayload.STICKER_PLACEHOLDER -> VisualMediaKind.STICKER
    ChatMessagePayload.GIF_PLACEHOLDER -> VisualMediaKind.GIF
    else -> null
}

internal fun conversationMediaViewerSession(
    items: List<ConversationMediaContent>,
    selectedItemId: String
): ConversationMediaViewerSession? =
    items.takeIf { media -> media.any { it.id == selectedItemId } }
        ?.let { ConversationMediaViewerSession(it, selectedItemId) }

@Composable
internal fun ConversationMediaViewer(
    session: ConversationMediaViewerSession,
    conversationTitle: String,
    viewModel: AppViewModel,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val initialPage = session.items.indexOfFirst { it.id == session.initialItemId }
            .coerceAtLeast(0)
    val pagerState = rememberPagerState(initialPage = initialPage) {
        session.items.size
    }
    val currentContent = session.items.getOrNull(pagerState.currentPage)
    val sender = when (currentContent) {
        is ConversationMediaContent.Image ->
            if (currentContent.message.isMine) "Tú" else conversationTitle
        is ConversationMediaContent.Video ->
            if (currentContent.transfer.direction == "SEND") "Tú" else conversationTitle
        null -> conversationTitle
    }
    val createdAt = when (currentContent) {
        is ConversationMediaContent.Image -> currentContent.message.clientCreatedAt
            .takeIf { it > 0L } ?: currentContent.message.createdAt
        is ConversationMediaContent.Video -> currentContent.transfer.createdAt
        null -> 0L
    }
    val activeVideo = currentContent as? ConversationMediaContent.Video
    val videoFile = remember(activeVideo?.id) {
        activeVideo?.let { viewModel.videoFileFor(it.transfer) }
    }
    var player by remember(session) { mutableStateOf<ExoPlayer?>(null) }
    LaunchedEffect(activeVideo?.id, videoFile?.absolutePath) {
        if (videoFile == null) {
            player?.apply {
                playWhenReady = false
                pause()
                clearMediaItems()
            }
        } else {
            val activePlayer = player ?: ExoPlayer.Builder(context).build().also {
                player = it
            }
            activePlayer.playWhenReady = false
            activePlayer.pause()
            activePlayer.clearMediaItems()
            activePlayer.setPlaybackParameters(PlaybackParameters(1f))
            activePlayer.setMediaItem(MediaItem.fromUri(Uri.fromFile(videoFile)))
            activePlayer.prepare()
            activePlayer.playWhenReady = true
        }
    }
    DisposableEffect(activeVideo?.id) {
        onDispose {
            player?.apply {
                playWhenReady = false
                pause()
            }
        }
    }
    DisposableEffect(session) {
        onDispose { player?.release() }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            Modifier.fillMaxSize()
                .background(Color.Black)
                .systemBarsPadding()
        ) {
            Row(
                Modifier.fillMaxWidth().background(Color(0xFF101416)).padding(
                    start = 4.dp,
                    end = 16.dp,
                    top = 4.dp,
                    bottom = 4.dp
                ),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onDismiss) {
                    MaterialSymbol("arrow_back", color = Color.White)
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        sender,
                        color = Color.White,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1
                    )
                    Text(
                        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                            .format(Date(createdAt)),
                        color = Color.White.copy(alpha = 0.72f),
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1
                    )
                }
                Text(
                    "${pagerState.currentPage + 1} de ${session.items.size}",
                    color = Color.White.copy(alpha = 0.82f),
                    style = MaterialTheme.typography.labelLarge
                )
            }

            HorizontalPager(
                state = pagerState,
                modifier = Modifier.weight(1f),
                key = { page -> session.items[page].id }
            ) { page ->
                val pageContent = session.items[page]
                ConversationMediaPage(
                    content = pageContent,
                    viewModel = viewModel,
                    isActive = page == pagerState.currentPage,
                    player = player.takeIf { page == pagerState.currentPage }
                )
            }
            if (currentContent is ConversationMediaContent.Video && videoFile == null) {
                Text(
                    "El video ya no está disponible en este dispositivo.",
                    Modifier.fillMaxWidth().padding(12.dp),
                    color = Color.White
                )
            }
        }
    }
}

@Composable
@OptIn(ExperimentalFoundationApi::class)
private fun ConversationMediaPage(
    content: ConversationMediaContent,
    viewModel: AppViewModel,
    isActive: Boolean,
    player: ExoPlayer?
) {
    when (content) {
        is ConversationMediaContent.Image -> {
            val imageState by produceState<ImageLoadState>(
                initialValue = ImageLoadState.Loading,
                content.message.id,
                content.kind
            ) {
                val bytes = when (content.kind) {
                    VisualMediaKind.IMAGE ->
                        viewModel.loadImageAttachment(content.message.id)
                    VisualMediaKind.STICKER ->
                        viewModel.loadStickerAttachment(content.message.id)
                    VisualMediaKind.GIF ->
                        viewModel.loadGifAttachment(content.message.id)
                }
                value = if (bytes == null) {
                    ImageLoadState.Missing
                } else if (content.kind == VisualMediaKind.GIF) {
                    ImageLoadState.Animated(bytes)
                } else {
                    withContext(Dispatchers.IO) {
                        decodeViewerImage(bytes)?.let(ImageLoadState::Ready)
                            ?: ImageLoadState.Missing
                    }
                }
            }
            var scale by remember(content.message.id) { mutableFloatStateOf(1f) }
            var imageOffset by remember(content.message.id) {
                mutableStateOf(androidx.compose.ui.geometry.Offset.Zero)
            }
            val transformState = rememberTransformableState { zoomChange, panChange, _ ->
                scale = (scale * zoomChange).coerceIn(1f, 5f)
                imageOffset = if (scale == 1f) {
                    androidx.compose.ui.geometry.Offset.Zero
                } else {
                    imageOffset + panChange
                }
            }
            val imageModifier = Modifier.fillMaxSize()
                .transformable(
                    state = transformState,
                    canPan = { scale > 1f }
                )
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = imageOffset.x
                    translationY = imageOffset.y
                }
            Box(
                Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                when (val state = imageState) {
                    ImageLoadState.Loading -> Text("Cargando imagen...", color = Color.White)
                    ImageLoadState.Missing -> Text(
                        "No se pudo cargar el contenido.",
                        color = Color.White
                    )
                    is ImageLoadState.Ready -> Image(
                        bitmap = state.bitmap,
                        contentDescription = content.message.plaintext,
                        contentScale = ContentScale.Fit,
                        modifier = imageModifier
                    )
                    is ImageLoadState.Animated -> AsyncImage(
                        model = state.bytes,
                        imageLoader = (LocalContext.current.applicationContext as JChatApplication)
                            .gifImageLoader,
                        contentDescription = "GIF compartido",
                        contentScale = ContentScale.Fit,
                        modifier = imageModifier
                    )
                }
            }
        }
        is ConversationMediaContent.Video -> {
            Column(Modifier.fillMaxSize()) {
                Box(
                    Modifier.weight(1f).fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    if (isActive && player != null) {
                        AndroidView(
                            factory = { viewContext ->
                                PlayerView(viewContext).apply {
                                    useController = false
                                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                                    setShutterBackgroundColor(android.graphics.Color.BLACK)
                                }
                            },
                            update = { it.player = player },
                            modifier = Modifier.fillMaxSize(),
                            onRelease = { it.player = null }
                        )
                    }
                }
                if (isActive && player != null) {
                    VideoPlaybackControls(player, content.id)
                }
            }
        }
    }
}
@Composable
private fun VideoPlaybackControls(player: ExoPlayer, contentId: String) {
    var position by remember(player) { mutableLongStateOf(0L) }
    var duration by remember(player) { mutableLongStateOf(0L) }
    var isPlaying by remember(player) { mutableStateOf(player.isPlaying) }
    var speed by remember(player, contentId) { mutableFloatStateOf(1f) }
    LaunchedEffect(player) {
        while (true) {
            position = player.currentPosition.coerceAtLeast(0L)
            duration = player.duration.takeIf { it > 0L } ?: 0L
            isPlaying = player.isPlaying
            delay(250)
        }
    }
    Column(
        Modifier.fillMaxWidth().background(Color(0xFF101416)).padding(
            horizontal = 12.dp,
            vertical = 8.dp
        )
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            TextButton(
                onClick = {
                    speed = when (speed) {
                        1f -> 1.5f
                        1.5f -> 2f
                        else -> 1f
                    }
                    player.setPlaybackParameters(PlaybackParameters(speed))
                }
            ) {
                Text("${speed}x", color = Color.White)
            }
            IconButton(
                onClick = {
                    if (player.isPlaying) player.pause() else player.play()
                    isPlaying = player.isPlaying
                },
                modifier = Modifier.size(44.dp)
            ) {
                MaterialSymbol(
                    if (isPlaying) "pause" else "play_arrow",
                    color = Color.White,
                    size = 28.sp
                )
            }
            Text(
                playbackTime(position),
                color = Color.White,
                style = MaterialTheme.typography.labelMedium
            )
            Slider(
                value = if (duration > 0L) position.toFloat().coerceIn(0f, duration.toFloat())
                else 0f,
                onValueChange = { player.seekTo(it.toLong()) },
                enabled = duration > 0L,
                valueRange = 0f..duration.coerceAtLeast(1L).toFloat(),
                modifier = Modifier.weight(1f)
            )
            Text(
                playbackTime(duration),
                color = Color.White,
                style = MaterialTheme.typography.labelMedium
            )
        }
    }
}

private sealed interface ImageLoadState {
    data object Loading : ImageLoadState
    data object Missing : ImageLoadState
    data class Ready(val bitmap: ImageBitmap) : ImageLoadState
    data class Animated(val bytes: ByteArray) : ImageLoadState
}

private fun decodeViewerImage(bytes: ByteArray): ImageBitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    var sampleSize = 1
    while (
        bounds.outWidth / sampleSize > MAX_VIEWER_IMAGE_DIMENSION ||
        bounds.outHeight / sampleSize > MAX_VIEWER_IMAGE_DIMENSION
    ) {
        sampleSize *= 2
    }
    return BitmapFactory.decodeByteArray(
        bytes,
        0,
        bytes.size,
        BitmapFactory.Options().apply { inSampleSize = sampleSize }
    )?.asImageBitmap()
}

private fun playbackTime(milliseconds: Long): String {
    val seconds = (milliseconds / 1000).coerceAtLeast(0)
    return "%02d:%02d".format(seconds / 60, seconds % 60)
}

private const val MAX_VIEWER_IMAGE_DIMENSION = 2048
