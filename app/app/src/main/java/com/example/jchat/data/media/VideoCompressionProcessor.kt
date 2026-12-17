package com.example.jchat.data.media

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

object VideoCompressionProcessor {
    suspend fun compress(context: Context, input: Uri, output: File): File =
        suspendCancellableCoroutine { continuation ->
            val mainHandler = Handler(Looper.getMainLooper())
            var transformer: Transformer? = null
            continuation.invokeOnCancellation {
                mainHandler.post {
                    transformer?.cancel()
                    output.delete()
                }
            }
            mainHandler.post {
                if (!continuation.isActive) return@post
                try {
                    output.parentFile?.let { parent ->
                        check(parent.exists() || parent.mkdirs()) {
                            "No se pudo crear el directorio para el video comprimido."
                        }
                    }
                    if (output.exists()) {
                        check(output.delete()) {
                            "No se pudo limpiar una exportación anterior."
                        }
                    }
                    val listener = object : Transformer.Listener {
                        override fun onCompleted(
                            composition: Composition,
                            exportResult: ExportResult
                        ) {
                            if (!output.isFile || output.length() == 0L) {
                                output.delete()
                                if (continuation.isActive) {
                                    continuation.resumeWithException(
                                        IllegalStateException(
                                            "El transcodificador no produjo un video."
                                        )
                                    )
                                }
                            } else if (continuation.isActive) {
                                continuation.resume(output)
                            }
                        }

                        override fun onError(
                            composition: Composition,
                            exportResult: ExportResult,
                            exportException: ExportException
                        ) {
                            output.delete()
                            if (continuation.isActive) {
                                continuation.resumeWithException(exportException)
                            }
                        }
                    }
                    val encoderFactory = DefaultEncoderFactory.Builder(context)
                        .setRequestedVideoEncoderSettings(
                            VideoEncoderSettings.Builder()
                                .setBitrate(VIDEO_BITRATE)
                                .setiFrameIntervalSeconds(2f)
                                .build()
                        )
                        .build()
                    val activeTransformer = Transformer.Builder(context)
                        .setVideoMimeType(MimeTypes.VIDEO_H264)
                        .setAudioMimeType(MimeTypes.AUDIO_AAC)
                        .setEncoderFactory(encoderFactory)
                        .addListener(listener)
                        .build()
                    transformer = activeTransformer
                    val editedMediaItem = EditedMediaItem.Builder(MediaItem.fromUri(input))
                        .setEffects(
                            Effects(
                                emptyList(),
                                listOf(Presentation.createForHeight(MAX_HEIGHT))
                            )
                        )
                        .build()
                    activeTransformer.start(editedMediaItem, output.absolutePath)
                } catch (exception: Exception) {
                    output.delete()
                    if (continuation.isActive) {
                        continuation.resumeWithException(exception)
                    }
                }
            }
        }

    private const val MAX_HEIGHT = 720
    private const val VIDEO_BITRATE = 1_500_000
}
