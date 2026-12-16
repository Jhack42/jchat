package com.example.jchat.data.media

import android.content.ContentResolver
import android.graphics.ImageDecoder
import android.net.Uri
import com.example.jchat.data.local.ChatMessagePayload
import com.example.jchat.data.local.GifImage
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

object GifImageProcessor {
    fun readGif(contentResolver: ContentResolver, uri: Uri): GifImage {
        val bytes = contentResolver.openInputStream(uri)?.use { input ->
            val header = ByteArray(GIF_HEADER_SIZE)
            var headerOffset = 0
            while (headerOffset < header.size) {
                val count = input.read(header, headerOffset, header.size - headerOffset)
                require(count > 0) { "El archivo GIF está incompleto." }
                headerOffset += count
            }
            val (width, height) = ChatMessagePayload.gifDimensionsFromHeader(header)
            val maxBytes = ChatMessagePayload.maxGifImageBytes(width, height)
            val output = ByteArrayOutputStream(minOf(maxBytes, INITIAL_BUFFER_SIZE))
            output.write(header)
            val buffer = ByteArray(BUFFER_SIZE)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                require(output.size() + count <= maxBytes) {
                    "El GIF supera el límite de 10 MiB para enviarlo por Realtime."
                }
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        } ?: throw IllegalArgumentException("No se pudo abrir el GIF seleccionado.")
        val (width, height) = ChatMessagePayload.gifDimensions(bytes)
        validateGifBytes(bytes, width, height)
        val payload = ChatMessagePayload.encodeGif(bytes)
        val decoded = requireNotNull(ChatMessagePayload.decodeGif(payload))
        return GifImage(
            bytes = bytes,
            width = width,
            height = height,
            sha256 = decoded.sha256
        )
    }

    fun validateGifBytes(bytes: ByteArray, expectedWidth: Int, expectedHeight: Int) {
        val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
        val drawable = ImageDecoder.decodeDrawable(source) { decoder, info, _ ->
            require(
                info.size.width == expectedWidth && info.size.height == expectedHeight
            ) { "Las dimensiones decodificadas del GIF no coinciden." }
            decoder.setTargetSampleSize(4)
        }
        require(drawable.intrinsicWidth > 0 && drawable.intrinsicHeight > 0) {
            "El GIF no contiene fotogramas decodificables."
        }
    }

    private const val GIF_HEADER_SIZE = 10
    private const val INITIAL_BUFFER_SIZE = 32 * 1024
    private const val BUFFER_SIZE = 8 * 1024
}
