package com.example.jchat.data.realtime

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.util.UUID

class FileTransferProtocolTest {
    @Test
    fun encodesAndDecodesRawUuidAndChunkHash() {
        val transferId = UUID.randomUUID().toString()
        val payload = ByteArray(FileTransferProtocol.DEFAULT_CHUNK_SIZE) { (it % 239).toByte() }

        val decoded = FileTransferProtocol.decodeChunk(
            FileTransferProtocol.encodeChunk(transferId, 17, payload)
        )

        assertEquals(transferId, decoded.transferId)
        assertEquals(17, decoded.chunkIndex)
        assertArrayEquals(payload, decoded.payload)
        assertEquals(64, decoded.sha256.length)
    }

    @Test
    fun rejectsCorruptedAndTruncatedChunkFrames() {
        val frame = FileTransferProtocol.encodeChunk(UUID.randomUUID().toString(), 0, byteArrayOf(1, 2, 3))
        val corrupted = frame.clone().also { it[it.lastIndex] = 4 }

        assertThrows(IllegalArgumentException::class.java) {
            FileTransferProtocol.decodeChunk(corrupted)
        }
        assertThrows(IllegalArgumentException::class.java) {
            FileTransferProtocol.decodeChunk(frame.copyOf(20))
        }
    }

    @Test
    fun rejectsNegativeChunkIndexesWhenEncoding() {
        assertThrows(IllegalArgumentException::class.java) {
            FileTransferProtocol.encodeChunk(UUID.randomUUID().toString(), -1, byteArrayOf(1))
        }
    }
}
