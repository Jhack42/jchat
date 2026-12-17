package com.example.jchat.features.conversation

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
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
import com.example.jchat.JChatApplication
import com.example.jchat.core.navigation.AppViewModel
import com.example.jchat.core.ui.MaterialSymbol
import com.example.jchat.data.local.LocalFileTransfer

@Composable
fun AudioTransferCard(
    transfer: LocalFileTransfer,
    acknowledgedChunks: Int,
    viewModel: AppViewModel,
    modifier: Modifier = Modifier,
    onDelete: (() -> Unit)? = null,
    onOpenConversation: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val playbackManager = (context.applicationContext as JChatApplication).audioPlaybackManager
    val playback by playbackManager.snapshot.collectAsState()
    val audioFile = viewModel.audioFileFor(transfer)
    val durationMs = transfer.audioDurationMs ?: playback.durationMs.takeIf {
        playback.transferId == transfer.transferId
    } ?: 0L
    val isCurrent = playback.transferId == transfer.transferId
    val canPlay = audioFile != null &&
        (transfer.direction == "SEND" || transfer.state == "COMPLETE")
    val progress = if (transfer.totalChunks <= 0) 0f
        else (acknowledgedChunks.toFloat() / transfer.totalChunks).coerceIn(0f, 1f)

    LaunchedEffect(transfer.transferId, audioFile?.absolutePath, playback.transferId, playback.isReady) {
        audioFile?.let {
            playbackManager.restoreIfNeeded(transfer.transferId, transfer.fileName, it)
        }
    }

    val saveAudio = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("audio/mpeg")
    ) { destination ->
        if (destination != null) viewModel.exportAudio(context, transfer, destination)
    }

    Surface(
        modifier.widthIn(max = 360.dp),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                MaterialSymbol(
                    "audio_file",
                    Modifier.padding(end = 8.dp),
                    color = MaterialTheme.colorScheme.primary
                )
                Column(Modifier.weight(1f)) {
                    Text(
                        transfer.fileName.removeSuffix(".zip"),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleSmall
                    )
                    Text(
                        buildList {
                            add(formatAudioDuration(transfer.audioDurationMs))
                            add(formatTransferSize(transfer.audioFileSize ?: transfer.fileSize))
                            transfer.audioBitrate?.let { add("${it / 1000} kbps") }
                            transfer.audioSampleRate?.let { add("${it / 1000} kHz") }
                            transfer.audioChannelCount?.let { add("$it ch") }
                            if (transfer.audioIsZip) add("ZIP")
                        }.joinToString(" · "),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(
                    enabled = canPlay,
                    onClick = {
                        audioFile?.let {
                            playbackManager.playOrToggle(
                                transfer.transferId,
                                transfer.fileName.removeSuffix(".zip"),
                                it
                            )
                        }
                    }
                ) {
                    MaterialSymbol(
                        if (isCurrent && playback.isPlaying) "pause" else "play_arrow",
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    if (isCurrent) formatAudioDuration(playback.positionMs) else "0:00",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Slider(
                    value = if (isCurrent) {
                        playback.positionMs.coerceIn(0, durationMs.coerceAtLeast(0)).toFloat()
                    } else {
                        0f
                    },
                    onValueChange = { playbackManager.seekTo(it.toLong()) },
                    valueRange = 0f..durationMs.coerceAtLeast(1).toFloat(),
                    enabled = isCurrent && playback.isReady && durationMs > 0,
                    modifier = Modifier.weight(1f).padding(horizontal = 4.dp)
                )
                Text(
                    formatAudioDuration(durationMs),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "${transferStateLabel(transfer.state)} · " +
                        "$acknowledgedChunks/${transfer.totalChunks}",
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (audioFile != null) {
                    TextButton(onClick = {
                        val fileName = transfer.fileName.removeSuffix(".zip")
                        saveAudio.launch(fileName)
                    }) {
                        Text("Guardar")
                    }
                }
                onOpenConversation?.let { openChat ->
                    TextButton(onClick = openChat) { Text("Chat") }
                }
                onDelete?.let { delete ->
                    TextButton(
                        enabled = transfer.state in setOf(
                            "COMPLETE", "CANCELLED", "ERROR", "EXPIRED"
                        ),
                        onClick = delete
                    ) {
                        Text("Eliminar")
                    }
                }
            }
            LinearProgressIndicator(
                progress = { if (transfer.state == "COMPLETE") 1f else progress },
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

private fun formatAudioDuration(durationMs: Long?): String {
    val seconds = (durationMs ?: 0L).coerceAtLeast(0) / 1_000
    val minutes = seconds / 60
    return if (minutes >= 60) {
        "%d:%02d:%02d".format(minutes / 60, minutes % 60, seconds % 60)
    } else {
        "%d:%02d".format(minutes, seconds % 60)
    }
}
