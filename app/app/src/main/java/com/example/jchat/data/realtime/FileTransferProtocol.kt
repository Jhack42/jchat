package com.example.jchat.data.realtime

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.UUID

data class FileChunkFrame(
    val transferId: String,
    val chunkIndex: Int,
    val payload: ByteArray,
    val sha256: String
)

object FileTransferProtocol {
    private val MAGIC = byteArrayOf('J'.code.toByte(), 'C'.code.toByte(), 'F'.code.toByte(), '1'.code.toByte())
    const val HEADER_SIZE = 60
    const val DEFAULT_CHUNK_SIZE = 256 * 1024
    const val MAX_CHUNK_SIZE = 256 * 1024

    fun encodeChunk(transferId: String, index: Int, payload: ByteArray): ByteArray {
        require(UUID.fromString(transferId).toString().equals(transferId, true))
        require(index >= 0 && payload.size <= MAX_CHUNK_SIZE)
        val hash = MessageDigest.getInstance("SHA-256").digest(payload)
        val buffer = ByteBuffer.allocate(HEADER_SIZE + payload.size).order(ByteOrder.BIG_ENDIAN)
        buffer.put(MAGIC)
        buffer.put(uuidBytes(transferId))
        buffer.putInt(index)
        buffer.putInt(payload.size)
        buffer.put(hash)
        buffer.put(payload)
        return buffer.array()
    }

    fun decodeChunk(frame: ByteArray): FileChunkFrame {
        require(frame.size >= HEADER_SIZE) { "El bloque recibido está truncado." }
        val buffer = ByteBuffer.wrap(frame).order(ByteOrder.BIG_ENDIAN)
        val magic = ByteArray(4)
        buffer.get(magic)
        require(magic.contentEquals(MAGIC)) { "El encabezado del bloque no es válido." }
        val transferId = UUID(buffer.long, buffer.long).toString()
        val index = buffer.int
        val payloadSize = buffer.int
        require(index >= 0 && payloadSize in 0..MAX_CHUNK_SIZE)
        require(frame.size == HEADER_SIZE + payloadSize) { "La longitud del bloque no coincide." }
        val expectedHash = ByteArray(32)
        buffer.get(expectedHash)
        val payload = ByteArray(payloadSize)
        buffer.get(payload)
        val actualHash = MessageDigest.getInstance("SHA-256").digest(payload)
        require(MessageDigest.isEqual(expectedHash, actualHash)) { "El hash del bloque no coincide." }
        return FileChunkFrame(transferId, index, payload, expectedHash.joinToString("") { "%02x".format(it) })
    }

    fun transferIdOrNull(frame: ByteArray): String? {
        if (frame.size < 20 || !frame.copyOfRange(0, 4).contentEquals(MAGIC)) return null
        return runCatching {
            val buffer = ByteBuffer.wrap(frame, 4, 16).order(ByteOrder.BIG_ENDIAN)
            UUID(buffer.long, buffer.long).toString()
        }.getOrNull()
    }

    private fun uuidBytes(value: String): ByteArray =
        ByteBuffer.allocate(16).putLong(UUID.fromString(value).mostSignificantBits)
            .putLong(UUID.fromString(value).leastSignificantBits).array()
}
