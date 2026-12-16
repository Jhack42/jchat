package com.example.jchat.data.local

import java.security.MessageDigest
import java.util.UUID

object ChatMessagePayload {
    const val IMAGE_PLACEHOLDER = "[Imagen]"
    const val STICKER_PLACEHOLDER = "[Sticker]"
    const val GIF_PLACEHOLDER = "[GIF]"
    const val MAX_IMAGE_BYTES = 190 * 1024
    const val MAX_REALTIME_PAYLOAD_CHARS = 262_144
    const val MAX_GIF_FILE_BYTES = 10 * 1024 * 1024
    const val MAX_GIF_REALTIME_PAYLOAD_CHARS = 14 * 1024 * 1024
    private val imageHeader = "JCHAT_IMAGE_V1\n".toByteArray(Charsets.US_ASCII)
    private val stickerHeader = "JCHAT_STICKER_V1\n".toByteArray(Charsets.US_ASCII)
    private val stickerReferenceHeader =
        "JCHAT_STICKER_REF_V1\n".toByteArray(Charsets.US_ASCII)
    private val gifHeader = "JCHAT_GIF_V1\n".toByteArray(Charsets.US_ASCII)
    private val gifReferenceHeader = "JCHAT_GIF_REF_V1\n".toByteArray(Charsets.US_ASCII)

    data class StickerContent(
        val format: String,
        val width: Int,
        val height: Int,
        val sha256: String,
        val bytes: ByteArray
    )

    data class GifContent(
        val width: Int,
        val height: Int,
        val sha256: String,
        val bytes: ByteArray
    )

    fun encodeImage(jpeg: ByteArray): ByteArray {
        require(jpeg.isNotEmpty()) { "La imagen está vacía." }
        require(jpeg.size <= MAX_IMAGE_BYTES) { "La imagen supera el tamaño máximo permitido." }
        return imageHeader + jpeg
    }

    fun displayText(payload: ByteArray): String =
        when {
            isImage(payload) -> IMAGE_PLACEHOLDER
            isSticker(payload) || isStickerReference(payload) -> STICKER_PLACEHOLDER
            isGif(payload) || isGifReference(payload) -> GIF_PLACEHOLDER
            else -> String(payload, Charsets.UTF_8)
        }

    fun isImage(payload: ByteArray): Boolean =
        payload.size > imageHeader.size &&
            imageHeader.indices.all { payload[it] == imageHeader[it] }

    fun imageBytes(payload: ByteArray): ByteArray? =
        if (isImage(payload)) payload.copyOfRange(imageHeader.size, payload.size) else null

    fun encodeSticker(
        bytes: ByteArray,
        format: String,
        width: Int,
        height: Int
    ): ByteArray {
        require(format in SUPPORTED_STICKER_FORMATS) { "El formato del sticker no es válido." }
        require(width in 1..MAX_STICKER_DIMENSION && height in 1..MAX_STICKER_DIMENSION) {
            "Las dimensiones del sticker no son válidas."
        }
        require(bytes.isNotEmpty()) { "El sticker está vacío." }
        val digest = sha256(bytes)
        val metadata = "$format\n$width\n$height\n$digest\n".toByteArray(Charsets.US_ASCII)
        val payload = stickerHeader + metadata + bytes
        require(encodedPayloadSize(payload.size) <= MAX_REALTIME_PAYLOAD_CHARS) {
            "El sticker supera el tamaño máximo permitido por Realtime."
        }
        return payload
    }

    fun decodeSticker(payload: ByteArray): StickerContent? {
        if (!startsWith(payload, stickerHeader)) return null
        require(encodedPayloadSize(payload.size) <= MAX_REALTIME_PAYLOAD_CHARS) {
            "El sticker recibido supera el tamaño máximo permitido."
        }
        var offset = stickerHeader.size
        fun readHeaderLine(): String {
            var lineEnd = offset
            while (lineEnd < payload.size && payload[lineEnd] != NEWLINE_BYTE) lineEnd += 1
            require(lineEnd < payload.size) { "El encabezado del sticker está incompleto." }
            val line = String(payload, offset, lineEnd - offset, Charsets.US_ASCII)
            offset = lineEnd + 1
            return line
        }
        val format = readHeaderLine()
        val width = readHeaderLine().toIntOrNull()
            ?: throw IllegalArgumentException("El ancho del sticker no es válido.")
        val height = readHeaderLine().toIntOrNull()
            ?: throw IllegalArgumentException("El alto del sticker no es válido.")
        val sha256 = readHeaderLine()
        require(format in SUPPORTED_STICKER_FORMATS) { "El formato recibido no es compatible." }
        require(width in 1..MAX_STICKER_DIMENSION && height in 1..MAX_STICKER_DIMENSION) {
            "Las dimensiones recibidas no son válidas."
        }
        require(sha256.matches(SHA256_PATTERN)) { "El hash del sticker no es válido." }
        require(offset < payload.size) { "El sticker recibido no contiene una imagen." }
        val bytes = payload.copyOfRange(offset, payload.size)
        require(sha256(bytes) == sha256) { "El hash del sticker recibido no coincide." }
        return StickerContent(format, width, height, sha256, bytes)
    }

    fun stickerReference(stickerId: String): ByteArray {
        UUID.fromString(stickerId)
        return stickerReferenceHeader + stickerId.toByteArray(Charsets.US_ASCII)
    }

    fun isSticker(payload: ByteArray): Boolean = startsWith(payload, stickerHeader)

    fun isStickerReference(payload: ByteArray): Boolean =
        startsWith(payload, stickerReferenceHeader)

    fun encodeGif(bytes: ByteArray): ByteArray {
        val (width, height) = gifDimensions(bytes)
        require(bytes.size <= maxGifImageBytes(width, height)) {
            "El GIF supera el límite de 10 MiB para enviarlo por Realtime."
        }
        val digest = sha256(bytes)
        val metadata = "GIF\n$width\n$height\n$digest\n".toByteArray(Charsets.US_ASCII)
        val payload = gifHeader + metadata + bytes
        require(encodedPayloadSize(payload.size) <= MAX_GIF_REALTIME_PAYLOAD_CHARS) {
            "El GIF supera el límite actual del payload Realtime."
        }
        return payload
    }

    fun decodeGif(payload: ByteArray): GifContent? {
        if (!startsWith(payload, gifHeader)) return null
        require(encodedPayloadSize(payload.size) <= MAX_GIF_REALTIME_PAYLOAD_CHARS) {
            "El GIF recibido supera el límite actual de Realtime."
        }
        var offset = gifHeader.size
        fun readHeaderLine(): String {
            var lineEnd = offset
            while (lineEnd < payload.size && payload[lineEnd] != NEWLINE_BYTE) lineEnd += 1
            require(lineEnd < payload.size) { "El encabezado del GIF está incompleto." }
            val line = String(payload, offset, lineEnd - offset, Charsets.US_ASCII)
            offset = lineEnd + 1
            return line
        }
        require(readHeaderLine() == "GIF") { "El formato del mensaje GIF no es válido." }
        val width = readHeaderLine().toIntOrNull()
            ?: throw IllegalArgumentException("El ancho del GIF no es válido.")
        val height = readHeaderLine().toIntOrNull()
            ?: throw IllegalArgumentException("El alto del GIF no es válido.")
        val digest = readHeaderLine()
        require(digest.matches(SHA256_PATTERN)) { "El hash del GIF no es válido." }
        require(offset < payload.size) { "El mensaje GIF no contiene datos." }
        val bytes = payload.copyOfRange(offset, payload.size)
        require(bytes.size <= MAX_GIF_FILE_BYTES) {
            "El GIF recibido supera el límite de 10 MiB."
        }
        val dimensions = gifDimensions(bytes)
        require(dimensions.first == width && dimensions.second == height) {
            "Las dimensiones del GIF no coinciden con sus metadatos."
        }
        require(sha256(bytes) == digest) { "El hash del GIF recibido no coincide." }
        return GifContent(width, height, digest, bytes)
    }

    fun gifReference(gifId: String): ByteArray {
        UUID.fromString(gifId)
        return gifReferenceHeader + gifId.toByteArray(Charsets.US_ASCII)
    }

    fun isGif(payload: ByteArray): Boolean = startsWith(payload, gifHeader)

    fun isGifReference(payload: ByteArray): Boolean =
        startsWith(payload, gifReferenceHeader)

    fun gifDimensions(bytes: ByteArray): Pair<Int, Int> {
        require(bytes.size >= GIF_HEADER_SIZE + 1) { "El archivo GIF está incompleto." }
        val dimensions = gifDimensionsFromHeader(bytes.copyOfRange(0, GIF_HEADER_SIZE))
        require(bytes.last() == GIF_TRAILER) { "El GIF no está completo." }
        return dimensions
    }

    fun gifDimensionsFromHeader(header: ByteArray): Pair<Int, Int> {
        require(header.size >= GIF_HEADER_SIZE) { "El encabezado GIF está incompleto." }
        require(header.asciiAt(0, "GIF87a") || header.asciiAt(0, "GIF89a")) {
            "El archivo seleccionado no es un GIF válido."
        }
        val width = unsignedShortLittleEndian(header, 6)
        val height = unsignedShortLittleEndian(header, 8)
        require(width in 1..MAX_GIF_DIMENSION && height in 1..MAX_GIF_DIMENSION) {
            "El GIF debe medir como máximo 1280 por 1280 píxeles."
        }
        require(width.toLong() * height <= MAX_GIF_PIXELS) {
            "El GIF supera el límite de píxeles permitido."
        }
        return width to height
    }

    fun maxGifImageBytes(width: Int, height: Int): Int {
        require(width in 1..MAX_GIF_DIMENSION && height in 1..MAX_GIF_DIMENSION) {
            "Las dimensiones del GIF no son válidas."
        }
        val metadataSize =
            "GIF\n$width\n$height\n${"0".repeat(64)}\n".toByteArray(Charsets.US_ASCII).size
        val headerSize = gifHeader.size + metadataSize
        var maximum = minOf(
            MAX_GIF_FILE_BYTES,
            (MAX_GIF_REALTIME_PAYLOAD_CHARS * 3 / 4) - headerSize
        )
        while (maximum > 0 &&
            encodedPayloadSize(headerSize + maximum) > MAX_GIF_REALTIME_PAYLOAD_CHARS
        ) {
            maximum -= 1
        }
        require(maximum > 0) { "No queda espacio para datos GIF en el payload Realtime." }
        return maximum
    }

    fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }

    fun encodedPayloadSize(byteCount: Int): Long =
        (byteCount.toLong() * 8 + 5) / 6

    fun canEncodeSticker(bytes: ByteArray, format: String, width: Int, height: Int): Boolean {
        if (format !in SUPPORTED_STICKER_FORMATS ||
            width !in 1..MAX_STICKER_DIMENSION ||
            height !in 1..MAX_STICKER_DIMENSION ||
            bytes.isEmpty()
        ) return false
        val metadataSize =
            "$format\n$width\n$height\n${"0".repeat(64)}\n".toByteArray(Charsets.US_ASCII).size
        return encodedPayloadSize(stickerHeader.size + metadataSize + bytes.size) <=
            MAX_REALTIME_PAYLOAD_CHARS
    }

    private fun startsWith(payload: ByteArray, header: ByteArray): Boolean =
        payload.size >= header.size && header.indices.all { payload[it] == header[it] }

    private fun ByteArray.asciiAt(offset: Int, expected: String): Boolean =
        offset + expected.length <= size &&
            expected.indices.all { this[offset + it].toInt().toChar() == expected[it] }

    private fun unsignedShortLittleEndian(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xff) or
            ((bytes[offset + 1].toInt() and 0xff) shl 8)

    private val SUPPORTED_STICKER_FORMATS = setOf("PNG", "WEBP")
    private val SHA256_PATTERN = Regex("[0-9a-f]{64}")
    private const val MAX_STICKER_DIMENSION = 512
    private const val MAX_GIF_DIMENSION = 1280
    private const val MAX_GIF_PIXELS = 1_228_800L
    private const val NEWLINE_BYTE = 0x0A.toByte()
    private const val GIF_HEADER_SIZE = 10
    private const val GIF_TRAILER = 0x3B.toByte()
}
