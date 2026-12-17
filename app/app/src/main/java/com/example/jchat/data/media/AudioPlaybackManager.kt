package com.example.jchat.data.media

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class AudioPlaybackSnapshot(
    val transferId: String? = null,
    val title: String = "",
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val isPlaying: Boolean = false,
    val isReady: Boolean = false
)

class AudioPlaybackManager(context: Context) {
    private val appContext = context.applicationContext
    private val preferences = appContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _snapshot = MutableStateFlow(
        AudioPlaybackSnapshot(
            transferId = preferences.getString(KEY_TRANSFER_ID, null),
            title = preferences.getString(KEY_TITLE, "").orEmpty(),
            positionMs = preferences.getLong(KEY_POSITION, 0)
        )
    )
    val snapshot: StateFlow<AudioPlaybackSnapshot> = _snapshot.asStateFlow()
    private val controllerFuture = MediaController.Builder(
        appContext,
        SessionToken(
            appContext,
            ComponentName(appContext, JChatAudioPlaybackService::class.java)
        )
    ).buildAsync()
    private var controller: MediaController? = null
    private var pendingRequest: Request? = null
    private var lastSavedPosition = -SAVE_INTERVAL_MS

    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            updateSnapshot(player)
        }
    }

    init {
        controllerFuture.addListener(
            {
                try {
                    controller = controllerFuture.get().also { player ->
                        player.addListener(playerListener)
                        pendingRequest?.let {
                            pendingRequest = null
                            applyRequest(player, it)
                        }
                        updateSnapshot(player)
                    }
                } catch (exception: Exception) {
                    Log.e(TAG, "No se pudo conectar con el reproductor de audio.", exception)
                }
            },
            appContext.mainExecutor
        )
        scope.launch {
            while (isActive) {
                controller?.let(::updateSnapshot)
                delay(TICK_INTERVAL_MS)
            }
        }
    }

    fun playOrToggle(transferId: String, title: String, file: File) {
        check(file.isFile) { "El audio local ya no está disponible." }
        val request = Request(
            transferId = transferId,
            title = title,
            uri = Uri.fromFile(file),
            positionMs = _snapshot.value.positionMs
                .takeIf { _snapshot.value.transferId == transferId }
                ?: 0,
            playWhenReady = true
        )
        val activeController = controller
        if (activeController == null) {
            pendingRequest = request
        } else if (activeController.currentMediaItem?.mediaId == transferId) {
            if (activeController.isPlaying) {
                activeController.pause()
            } else {
                if (activeController.playbackState == Player.STATE_ENDED) {
                    activeController.seekTo(0)
                }
                activeController.play()
            }
        } else {
            applyRequest(activeController, request)
        }
    }

    fun restoreIfNeeded(transferId: String, title: String, file: File) {
        if (_snapshot.value.transferId != transferId || _snapshot.value.isReady || !file.isFile) {
            return
        }
        val request = Request(
            transferId = transferId,
            title = title,
            uri = Uri.fromFile(file),
            positionMs = _snapshot.value.positionMs.coerceAtLeast(0),
            playWhenReady = false
        )
        controller?.let { applyRequest(it, request) } ?: run { pendingRequest = request }
    }

    fun seekTo(positionMs: Long) {
        controller?.seekTo(positionMs.coerceAtLeast(0))
    }

    fun pause() {
        controller?.pause()
    }

    fun stopIfCurrent(transferId: String) {
        val player = controller ?: return
        if (player.currentMediaItem?.mediaId != transferId) return
        player.stop()
        player.clearMediaItems()
        preferences.edit().remove(KEY_TRANSFER_ID).remove(KEY_TITLE).remove(KEY_POSITION).apply()
        _snapshot.value = AudioPlaybackSnapshot()
    }

    private fun applyRequest(player: MediaController, request: Request) {
        val item = MediaItem.Builder()
            .setMediaId(request.transferId)
            .setUri(request.uri)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(request.title)
                    .setArtist("JChat")
                    .setIsPlayable(true)
                    .build()
            )
            .build()
        player.setMediaItem(item, request.positionMs)
        player.prepare()
        if (request.playWhenReady) player.play()
        updateSnapshot(player)
    }

    private fun updateSnapshot(player: Player) {
        val id = player.currentMediaItem?.mediaId
        if (id == null) {
            _snapshot.value = _snapshot.value.copy(isPlaying = false, isReady = false)
            return
        }
        val position = player.currentPosition.coerceAtLeast(0)
        val duration = player.duration.takeIf { it > 0 } ?: 0L
        val title = player.mediaMetadata.title?.toString().orEmpty()
        if (_snapshot.value.transferId != id) lastSavedPosition = -SAVE_INTERVAL_MS
        _snapshot.value = AudioPlaybackSnapshot(
            transferId = id,
            title = title,
            positionMs = position,
            durationMs = duration,
            isPlaying = player.isPlaying,
            isReady = player.currentMediaItem != null
        )
        if (position - lastSavedPosition >= SAVE_INTERVAL_MS) {
            preferences.edit()
                .putString(KEY_TRANSFER_ID, id)
                .putString(KEY_TITLE, title)
                .putLong(KEY_POSITION, position)
                .apply()
            lastSavedPosition = position
        }
    }

    private data class Request(
        val transferId: String,
        val title: String,
        val uri: Uri,
        val positionMs: Long,
        val playWhenReady: Boolean
    )

    private companion object {
        const val TAG = "JChatAudio"
        const val PREFERENCES = "jchat_audio_playback"
        const val KEY_TRANSFER_ID = "transfer_id"
        const val KEY_TITLE = "title"
        const val KEY_POSITION = "position_ms"
        const val TICK_INTERVAL_MS = 500L
        const val SAVE_INTERVAL_MS = 2_000L
    }
}
