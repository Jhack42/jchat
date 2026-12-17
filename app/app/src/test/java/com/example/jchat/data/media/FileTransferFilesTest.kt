package com.example.jchat.data.media

import java.nio.file.Files
import java.util.UUID
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FileTransferFilesTest {
    @Test
    fun scopesPrivateAudioFilesByServerAccountAndConversation() {
        val root = Files.createTempDirectory("jchat-transfer-scope-test").toFile()
        val files = FileTransferFiles(root)
        val transferId = UUID.randomUUID().toString()

        try {
            val first = files.createAudioOutput(
                "https://server.example",
                "account-a",
                transferId,
                "conversation-a"
            )
            val secondConversation = files.createAudioOutput(
                "https://server.example",
                "account-a",
                transferId,
                "conversation-b"
            )
            val otherAccount = files.createAudioOutput(
                "https://server.example",
                "account-b",
                transferId,
                "conversation-a"
            )
            val otherServer = files.createAudioOutput(
                "https://other.example",
                "account-a",
                transferId,
                "conversation-a"
            )

            assertNotEquals(first.canonicalPath, secondConversation.canonicalPath)
            assertNotEquals(first.canonicalPath, otherAccount.canonicalPath)
            assertNotEquals(first.canonicalPath, otherServer.canonicalPath)
            assertTrue(requireNotNull(first.parentFile).isDirectory)
        } finally {
            root.deleteRecursively()
        }
    }
}
