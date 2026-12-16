package com.example.jchat.data.media

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import com.example.jchat.data.local.ChatMessagePayload
import java.io.ByteArrayOutputStream

object ImageAttachmentProcessor {
    private const val MAX_DIMENSION = 1280

    fun compressJpeg(contentResolver: ContentResolver, uri: Uri): ByteArray {
        val bounds = runStage("OPEN_IMAGE") {
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            val inputStream = contentResolver.openInputStream(uri)
                ?: error("El proveedor no devolvió un flujo de lectura.")
            inputStream.use {
                BitmapFactory.decodeStream(it, null, options)
            }
            options
        }
        runStage("VALIDATE_IMAGE") {
            require(bounds.outWidth > 0 && bounds.outHeight > 0) {
                "El archivo no contiene una imagen válida."
            }
        }

        var sampleSize = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sampleSize > MAX_DIMENSION) {
            sampleSize *= 2
        }
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        var bitmap = runStage("DECODE_IMAGE") {
            contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, options)
            } ?: error("El decodificador no pudo leer la imagen.")
        }

        try {
            val orientation = runStage("READ_EXIF") {
                contentResolver.openInputStream(uri)?.use {
                    ExifInterface(it).getAttributeInt(
                        ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL
                    )
                } ?: ExifInterface.ORIENTATION_NORMAL
            }
            val rotation = when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
            if (rotation != 0f) {
                val rotated = Bitmap.createBitmap(
                    bitmap,
                    0,
                    0,
                    bitmap.width,
                    bitmap.height,
                    Matrix().apply { postRotate(rotation) },
                    true
                )
                if (rotated !== bitmap) {
                    bitmap.recycle()
                    bitmap = rotated
                }
            }

            return runStage("COMPRESS_IMAGE") {
                var quality = 88
                repeat(MAX_COMPRESSION_ATTEMPTS) {
                    val output = ByteArrayOutputStream()
                    check(bitmap.compress(Bitmap.CompressFormat.JPEG, quality, output)) {
                        "La codificación JPEG falló."
                    }
                    val bytes = output.toByteArray()
                    if (bytes.size <= ChatMessagePayload.MAX_IMAGE_BYTES) return@runStage bytes

                    quality = (quality - 10).coerceAtLeast(45)
                    val width = (bitmap.width * 0.8f).toInt().coerceAtLeast(1)
                    val height = (bitmap.height * 0.8f).toInt().coerceAtLeast(1)
                    if (width == bitmap.width && height == bitmap.height) return@repeat
                    val resized = Bitmap.createScaledBitmap(bitmap, width, height, true)
                    if (resized !== bitmap) {
                        bitmap.recycle()
                        bitmap = resized
                    }
                }
                error("La imagen supera el tamaño máximo después de comprimirla.")
            }
        } finally {
            bitmap.recycle()
        }
    }

    private inline fun <T> runStage(stage: String, block: () -> T): T = try {
        block()
    } catch (exception: ImageAttachmentProcessingException) {
        throw exception
    } catch (exception: Exception) {
        throw ImageAttachmentProcessingException(stage, exception)
    }

    private const val MAX_COMPRESSION_ATTEMPTS = 8
}

class ImageAttachmentProcessingException(
    val stage: String,
    cause: Throwable
) : Exception("No se pudo preparar la imagen.", cause)
