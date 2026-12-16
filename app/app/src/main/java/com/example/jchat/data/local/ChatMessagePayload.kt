package com.example.jchat.data.local

object ChatMessagePayload {
    const val IMAGE_PLACEHOLDER = "[Imagen]"
    const val MAX_IMAGE_BYTES = 190 * 1024
    private val imageHeader = "JCHAT_IMAGE_V1\n".toByteArray(Charsets.US_ASCII)

    fun encodeImage(jpeg: ByteArray): ByteArray {
        require(jpeg.isNotEmpty()) { "La imagen está vacía." }
        require(jpeg.size <= MAX_IMAGE_BYTES) { "La imagen supera el tamaño máximo permitido." }
        return imageHeader + jpeg
    }

    fun displayText(payload: ByteArray): String =
        if (isImage(payload)) IMAGE_PLACEHOLDER else String(payload, Charsets.UTF_8)

    fun isImage(payload: ByteArray): Boolean =
        payload.size > imageHeader.size &&
            imageHeader.indices.all { payload[it] == imageHeader[it] }

    fun imageBytes(payload: ByteArray): ByteArray? =
        if (isImage(payload)) payload.copyOfRange(imageHeader.size, payload.size) else null
}
