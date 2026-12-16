package com.example.jchat.data.media

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import com.example.jchat.data.local.ChatMessagePayload
import com.example.jchat.data.local.StickerImage
import java.io.ByteArrayOutputStream

object StickerImageProcessor {
    private const val MAX_SOURCE_PIXELS = 80_000_000L
    private const val MAX_DECODED_DIMENSION = 2048
    private val OUTPUT_SIZES = listOf(512, 384, 256, 192, 128)
    private val PNG_SIGNATURE =
        byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)

    fun createPng(contentResolver: ContentResolver, uri: Uri): StickerImage {
        val bounds = contentResolver.openInputStream(uri)?.use { input ->
            BitmapFactory.Options().apply {
                inJustDecodeBounds = true
                BitmapFactory.decodeStream(input, null, this)
            }
        } ?: error("No se pudo leer la imagen seleccionada.")
        requireValidSourceBounds(bounds.outWidth, bounds.outHeight)

        var sampleSize = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sampleSize > MAX_DECODED_DIMENSION) {
            sampleSize *= 2
        }
        var bitmap = contentResolver.openInputStream(uri)?.use { input ->
            BitmapFactory.decodeStream(
                input,
                null,
                BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
            )
        } ?: error("No se pudo decodificar la imagen seleccionada.")

        try {
            val orientation = contentResolver.openInputStream(uri)?.use { input ->
                ExifInterface(input).getAttributeInt(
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
            val side = minOf(bitmap.width, bitmap.height)
            val cropped = Bitmap.createBitmap(
                bitmap,
                (bitmap.width - side) / 2,
                (bitmap.height - side) / 2,
                side,
                side
            )
            try {
                OUTPUT_SIZES.forEach { outputSize ->
                    val scaled = Bitmap.createScaledBitmap(
                        cropped,
                        outputSize,
                        outputSize,
                        true
                    )
                    try {
                        val output = ByteArrayOutputStream()
                        check(scaled.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                            "No se pudo codificar el sticker."
                        }
                        val bytes = output.toByteArray()
                        if (ChatMessagePayload.canEncodeSticker(bytes, "PNG", outputSize, outputSize)) {
                            return StickerImage(
                                bytes = bytes,
                                width = outputSize,
                                height = outputSize,
                                format = "PNG",
                                sha256 = ChatMessagePayload.sha256(bytes)
                            )
                        }
                    } finally {
                        if (scaled !== cropped) scaled.recycle()
                    }
                }
            } finally {
                if (cropped !== bitmap) cropped.recycle()
            }
        } finally {
            bitmap.recycle()
        }
        error("El sticker supera el tamaño máximo admitido por Realtime.")
    }

    fun validateReceivedSticker(sticker: ChatMessagePayload.StickerContent) {
        require(sticker.width in 1..512 && sticker.height in 1..512) {
            "Las dimensiones recibidas del sticker no son válidas."
        }
        validateStaticImageFormat(sticker.bytes, sticker.format)
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(sticker.bytes, 0, sticker.bytes.size, options)
        val expectedMimeType = when (sticker.format) {
            "PNG" -> "image/png"
            "WEBP" -> "image/webp"
            else -> error("El formato del sticker no está permitido.")
        }
        require(options.outMimeType == expectedMimeType) {
            "El contenido no coincide con el formato declarado del sticker."
        }
        require(options.outWidth == sticker.width && options.outHeight == sticker.height) {
            "Las dimensiones del sticker no coinciden con sus metadatos."
        }
    }

    private fun validateStaticImageFormat(bytes: ByteArray, format: String) {
        when (format) {
            "PNG" -> {
                require(bytes.startsWith(PNG_SIGNATURE)) {
                    "El contenido no tiene una firma PNG válida."
                }
                var offset = PNG_SIGNATURE.size
                var foundEnd = false
                while (offset + 12 <= bytes.size) {
                    val chunkLength =
                        ((bytes[offset].toLong() and 0xff) shl 24) or
                            ((bytes[offset + 1].toLong() and 0xff) shl 16) or
                            ((bytes[offset + 2].toLong() and 0xff) shl 8) or
                            (bytes[offset + 3].toLong() and 0xff)
                    val type = String(bytes, offset + 4, 4, Charsets.US_ASCII)
                    require(type != "acTL") { "Los stickers animados no están disponibles." }
                    require(chunkLength <= bytes.size - offset - 12) {
                        "El archivo PNG del sticker está incompleto."
                    }
                    offset += chunkLength.toInt() + 12
                    if (type == "IEND") {
                        foundEnd = true
                        break
                    }
                }
                require(foundEnd) { "El archivo PNG del sticker no está completo." }
            }
            "WEBP" -> {
                require(
                    bytes.size >= 12 &&
                        bytes.asciiAt(0, "RIFF") &&
                        bytes.asciiAt(8, "WEBP")
                ) { "El contenido no tiene una firma WebP válida." }
                var offset = 12
                var foundImageChunk = false
                while (offset + 8 <= bytes.size) {
                    val type = String(bytes, offset, 4, Charsets.US_ASCII)
                    val chunkLength = readLittleEndianInt(bytes, offset + 4)
                    require(chunkLength >= 0 && chunkLength <= bytes.size - offset - 8) {
                        "El archivo WebP del sticker está incompleto."
                    }
                    require(type != "ANIM" && type != "ANMF") {
                        "Los stickers animados no están disponibles."
                    }
                    if (type == "VP8X" && chunkLength > 0) {
                        require((bytes[offset + 8].toInt() and 0x02) == 0) {
                            "Los stickers animados no están disponibles."
                        }
                    }
                    if (type == "VP8 " || type == "VP8L") foundImageChunk = true
                    require(
                        chunkLength + (chunkLength and 1) <= bytes.size - offset - 8
                    ) { "El relleno del archivo WebP está incompleto." }
                    offset += chunkLength + 8 + (chunkLength and 1)
                }
                require(foundImageChunk) { "El archivo WebP no contiene una imagen." }
            }
            else -> error("El formato del sticker no está permitido.")
        }
    }

    private fun readLittleEndianInt(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xff) or
            ((bytes[offset + 1].toInt() and 0xff) shl 8) or
            ((bytes[offset + 2].toInt() and 0xff) shl 16) or
            ((bytes[offset + 3].toInt() and 0xff) shl 24)

    private fun ByteArray.asciiAt(offset: Int, expected: String): Boolean =
        offset + expected.length <= size &&
            expected.indices.all { this[offset + it].toInt().toChar() == expected[it] }

    private fun ByteArray.startsWith(prefix: ByteArray): Boolean =
        size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }

    private fun requireValidSourceBounds(width: Int, height: Int) {
        require(width > 0 && height > 0) { "El archivo no contiene una imagen válida." }
        require(width.toLong() * height <= MAX_SOURCE_PIXELS) {
            "La imagen seleccionada supera el límite de píxeles."
        }
    }
}
