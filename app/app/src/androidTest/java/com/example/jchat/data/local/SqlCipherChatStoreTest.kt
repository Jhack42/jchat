package com.example.jchat.data.local

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.jchat.data.local.ConversationSettings
import com.example.jchat.data.local.MessageEncryptionMode
import java.io.File
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SqlCipherChatStoreTest {
    @Test
    fun startsOrReusesADirectConversationForTheSameServerAccount() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = SqlCipherChatStore(context)
        val suffix = UUID.randomUUID().toString()
        val serverOrigin = "https://$suffix.invalid"

        store.open()
        val firstId = store.startDirectConversation(serverOrigin, "42", "Contacto")
        val secondId = store.startDirectConversation(serverOrigin, "42", "Contacto actualizado")
        val conversation = store.conversations().single { it.id == firstId }

        assertEquals(firstId, secondId)
        assertEquals("Contacto actualizado", conversation.title)
        assertEquals("42", conversation.remoteUserId)
        store.close()
    }

    @Test
    fun persistsMessagesInEncryptedDatabase() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = SqlCipherChatStore(context)
        val suffix = UUID.randomUUID().toString()
        val serverOrigin = "https://$suffix.invalid"
        val conversationId = "conversation-$suffix"
        val messageId = "message-$suffix"
        val secretText = "encrypted-message-$suffix"

        store.open()
        store.saveServer(serverOrigin, "server-$suffix", null)
        store.saveConversation(conversationId, serverOrigin, "DIRECT", "Contact-$suffix")
        store.saveMessage(
            messageId = messageId,
            conversationId = conversationId,
            senderIdentityRef = "identity-$suffix",
            createdAt = System.currentTimeMillis(),
            plaintext = secretText,
            encryptedEnvelope = byteArrayOf(1, 2, 3),
            deliveryState = "QUEUED",
            isMine = true
        )
        store.close()

        val reopenedStore = SqlCipherChatStore(context)
        reopenedStore.open()
        assertEquals(secretText, reopenedStore.messages(conversationId).single().plaintext)
        assertEquals(
            messageId,
            reopenedStore.pendingPackets().single { it.messageId == messageId }.messageId
        )
        reopenedStore.updateDeliveryState(messageId, "DELIVERED")
        assertTrue(reopenedStore.pendingPackets().none { it.messageId == messageId })
        val databaseFile = context.getDatabasePath("jchat-local.db")
        val header = String(databaseFile.readBytes().take(16).toByteArray(), Charsets.ISO_8859_1)
        assertFalse(header.startsWith("SQLite format 3"))
        val databaseDirectory = databaseFile.parentFile
        val databaseFiles = requireNotNull(databaseDirectory).listFiles().orEmpty()
        assertTrue(databaseFiles.isNotEmpty())
        databaseFiles.forEach { file ->
            assertFalse(String(File(file.path).readBytes(), Charsets.ISO_8859_1).contains(secretText))
        }
        reopenedStore.close()
    }

    @Test
    fun persistsConversationPreferencesAndPerMessageEncryptionMode() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = SqlCipherChatStore(context)
        val suffix = UUID.randomUUID().toString()
        val serverOrigin = "https://$suffix.invalid"
        val conversationId = "conversation-$suffix"

        store.open()
        store.saveServer(serverOrigin, null, null)
        store.saveConversation(conversationId, serverOrigin, "DIRECT", "Contact-$suffix")
        store.updateConversationSettings(
            conversationId,
            ConversationSettings(
                e2eeEnabled = true,
                notificationsEnabled = false,
                notificationSoundUri = "content://settings/system/notification_sound",
                vibrationEnabled = false
            )
        )
        store.saveMessage(
            messageId = "message-$suffix",
            conversationId = conversationId,
            senderIdentityRef = "identity-$suffix",
            createdAt = System.currentTimeMillis(),
            plaintext = "message-$suffix",
            encryptedEnvelope = byteArrayOf(1, 2, 3),
            deliveryState = "SENT",
            isMine = false,
            encryptionMode = MessageEncryptionMode.E2EE
        )
        store.close()

        val reopenedStore = SqlCipherChatStore(context)
        reopenedStore.open()
        val conversation = reopenedStore.conversations().single { it.id == conversationId }
        val message = reopenedStore.messages(conversationId).single()
        assertTrue(conversation.e2eeEnabled)
        assertFalse(conversation.notificationsEnabled)
        assertEquals("content://settings/system/notification_sound", conversation.notificationSoundUri)
        assertFalse(conversation.vibrationEnabled)
        assertEquals(MessageEncryptionMode.E2EE, message.encryptionMode)
        reopenedStore.close()
    }
}
