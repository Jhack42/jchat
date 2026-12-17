package com.example.jchat.data.media

import java.io.File
import java.io.FileInputStream
import java.nio.file.Files
import java.util.zip.ZipInputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class Mp3TransferProcessorTest {
    @Test
    fun zipPreservesMp3BytesAndUsesOnlyTheSanitizedEntryName() {
        val directory = Files.createTempDirectory("jchat-mp3-zip-test").toFile()
        val source = File(directory, "input.mp3")
        val archive = File(directory, "output.zip")
        val originalBytes = ByteArray(128 * 1024) { (it % 251).toByte() }
        source.writeBytes(originalBytes)

        try {
            Mp3TransferProcessor.zipMp3(source, archive, "../selected-song.mp3")

            ZipInputStream(FileInputStream(archive)).use { zip ->
                val entry = zip.nextEntry
                assertEquals("selected-song.mp3", entry?.name)
                assertArrayEquals(originalBytes, zip.readBytes())
                assertEquals(null, zip.nextEntry)
            }
        } finally {
            source.delete()
            archive.delete()
            directory.delete()
        }
    }
}
