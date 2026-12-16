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
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, bounds)
        } ?: error("No se pudo abrir la imagen.")
        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "El archivo no es una imagen válida." }

        var sampleSize = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sampleSize > MAX_DIMENSION) {
            sampleSize *= 2
        }
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        var bitmap = contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, options)
        } ?: error("No se pudo decodificar la imagen.")

        try {
            val orientation = contentResolver.openInputStream(uri)?.use {
                ExifInterface(it).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            } ?: ExifInterface.ORIENTATION_NORMAL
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

            var quality = 88
            repeat(MAX_COMPRESSION_ATTEMPTS) {
                val output = ByteArrayOutputStream()
                bitmap.compress(Bitmap.CompressFormat.JPEG, quality, output)
                val bytes = output.toByteArray()
                if (bytes.size <= ChatMessagePayload.MAX_IMAGE_BYTES) return bytes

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
            error("No se pudo reducir la imagen al tamaño máximo permitido.")
        } finally {
            bitmap.recycle()
        }
    }

    private const val MAX_COMPRESSION_ATTEMPTS = 8
}
