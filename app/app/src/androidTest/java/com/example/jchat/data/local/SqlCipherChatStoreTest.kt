package com.example.jchat.data.local

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.jchat.data.auth.IdentityKeyService
import com.example.jchat.data.local.ConversationSettings
import com.example.jchat.data.local.MessageEncryptionMode
import com.example.jchat.data.local.MessagePersistenceMode
import java.io.File
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SqlCipherChatStoreTest {
    @Test
    fun persistsAndClearsLocalProfilePhotoReference() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val serverOrigin = "https://${UUID.randomUUID()}.invalid"
        val userId = "profile-user"
        val imagePath = "profile/account/avatar.jpg"
        val store = SqlCipherChatStore(context)

        store.open()
        store.saveProfilePhotoPath(serverOrigin, userId, imagePath)
        assertEquals(imagePath, store.profilePhotoPath(serverOrigin, userId))
        store.close()

        val reopenedStore = SqlCipherChatStore(context)
        reopenedStore.open()
        assertEquals(imagePath, reopenedStore.profilePhotoPath(serverOrigin, userId))
        reopenedStore.clearProfilePhotoPath(serverOrigin, userId)
        assertNull(reopenedStore.profilePhotoPath(serverOrigin, userId))
        reopenedStore.close()
    }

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
    fun keepsConversationsSeparateBetweenLocalAccounts() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = SqlCipherChatStore(context)
        val serverOrigin = "https://${UUID.randomUUID()}.invalid"

        store.open()
        val legacyId = store.startDirectConversation(serverOrigin, "42", "Anterior")
        store.claimLegacyConversations(serverOrigin, "account-a")
        val accountAId = store.startDirectConversation(
            serverOrigin,
            "42",
            "Cuenta A",
            "account-a"
        )
        val accountBId = store.startDirectConversation(
            serverOrigin,
            "42",
            "Cuenta B",
            "account-b"
        )

        assertEquals(legacyId, accountAId)
        assertNotEquals(accountAId, accountBId)
        assertEquals(listOf(legacyId), store.conversations("account-a").map { it.id })
        assertEquals(listOf(accountBId), store.conversations("account-b").map { it.id })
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
        val pendingPacket = reopenedStore.pendingPackets().single { it.messageId == messageId }
        assertEquals(messageId, pendingPacket.messageId)
        assertNull(pendingPacket.recipientIdentityId)
        assertNull(pendingPacket.recipientDeviceId)
        reopenedStore.updateDeliveryState(messageId, "DELIVERED")
        assertTrue(reopenedStore.pendingPackets().none { it.messageId == messageId })
        val failedMessageId = "failed-$suffix"
        reopenedStore.saveMessage(
            messageId = failedMessageId,
            conversationId = conversationId,
            senderIdentityRef = "identity-$suffix",
            createdAt = System.currentTimeMillis(),
            plaintext = "failed-$suffix",
            encryptedEnvelope = byteArrayOf(4, 5, 6),
            deliveryState = "QUEUED",
            isMine = true
        )
        reopenedStore.updateDeliveryState(failedMessageId, "FAILED")
        assertTrue(reopenedStore.pendingPackets().none { it.messageId == failedMessageId })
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
                vibrationEnabled = false,
                persistenceMode = MessagePersistenceMode.POSTGRESQL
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
            encryptionMode = MessageEncryptionMode.E2EE,
            deliveryDiagnostic = "message_id=message-$suffix\nstate=SENT\ndetail=Rust aceptó el paquete."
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
        assertEquals(MessagePersistenceMode.POSTGRESQL, conversation.persistenceMode)
        assertEquals(MessageEncryptionMode.E2EE, message.encryptionMode)
        assertEquals(
            "message_id=message-$suffix\nstate=SENT\ndetail=Rust aceptó el paquete.",
            message.deliveryDiagnostic
        )
        reopenedStore.close()
    }

    @Test
    fun preservesOriginalTimeAndDeduplicatesByMessageId() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = SqlCipherChatStore(context)
        val suffix = UUID.randomUUID().toString()
        val serverOrigin = "https://$suffix.invalid"
        val conversationId = "conversation-$suffix"
        val messageId = "message-$suffix"
        val originalCreatedAt = 1_700_000_000_000L

        store.open()
        store.saveServer(serverOrigin, null, null)
        store.saveConversation(conversationId, serverOrigin, "DIRECT", "Contact-$suffix")
        assertEquals(1L, store.nextMessageSequence(conversationId, "device-$suffix"))
        assertEquals(2L, store.nextMessageSequence(conversationId, "device-$suffix"))
        assertTrue(
            store.saveMessage(
                messageId = messageId,
                conversationId = conversationId,
                senderIdentityRef = "identity-$suffix",
                senderDeviceId = "device-$suffix",
                createdAt = originalCreatedAt,
                plaintext = "message-$suffix",
                encryptedEnvelope = byteArrayOf(1, 2, 3),
                deliveryState = "DELIVERED",
                isMine = false,
                clientCreatedAt = originalCreatedAt,
                senderSequence = 2L,
                acceptedAt = originalCreatedAt + 100L,
                deliveredAt = originalCreatedAt + 1_200L
            )
        )
        assertFalse(
            store.saveMessage(
                messageId = messageId,
                conversationId = conversationId,
                senderIdentityRef = "identity-$suffix",
                senderDeviceId = "device-$suffix",
                createdAt = originalCreatedAt + 2_000L,
                plaintext = "duplicate-$suffix",
                encryptedEnvelope = byteArrayOf(4, 5, 6),
                deliveryState = "DELIVERED",
                isMine = false,
                clientCreatedAt = originalCreatedAt + 2_000L,
                senderSequence = 2L
            )
        )

        val message = store.messages(conversationId).single()
        assertEquals(originalCreatedAt, message.clientCreatedAt)
        assertEquals(2L, message.senderSequence)
        assertEquals(originalCreatedAt + 1_200L, message.deliveredAt)
        assertEquals("message-$suffix", message.plaintext)
        store.close()
    }

    @Test
    fun persistsIdentityAndDeviceSeedsOnlyInsideSqlCipher() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val serverOrigin = "https://${UUID.randomUUID()}.invalid"
        val remoteUserId = "user-${UUID.randomUUID()}"
        val store = SqlCipherChatStore(context)
        val material = IdentityKeyService.generate()
        val proof = "identity-key-storage-test".toByteArray(Charsets.UTF_8)
        val identitySignature = material.signIdentity(proof)
        val deviceSignature = material.signDevice(proof)

        store.open()
        store.saveAccount(serverOrigin, remoteUserId, "$remoteUserId@example.invalid", null)
        store.savePendingIdentityKeys(serverOrigin, remoteUserId, material)
        store.close()
        material.close()

        val reopenedStore = SqlCipherChatStore(context)
        reopenedStore.open()
        val storedIdentity = requireNotNull(reopenedStore.identityKey(material.identityRef))
        val storedDevice = requireNotNull(
            reopenedStore.pendingDeviceKey(serverOrigin, remoteUserId, material.identityRef)
        )
        try {
            assertEquals(storedIdentity.keyId, reopenedStore.identityKeyId(material.identityRef))
            assertTrue(
                IdentityKeyService.verify(storedIdentity.publicKey, proof, identitySignature)
            )
            assertTrue(IdentityKeyService.verify(storedDevice.publicKey, proof, deviceSignature))
            reopenedStore.markIdentityBootstrapped(
                serverOrigin,
                remoteUserId,
                material.identityRef,
                storedDevice.keyId,
                UUID.randomUUID().toString()
            )
            assertTrue(
                reopenedStore.activeDeviceKey(serverOrigin, remoteUserId, material.identityRef) != null
            )
            assertTrue(
                reopenedStore.pendingDeviceKey(serverOrigin, remoteUserId, material.identityRef) == null
            )
        } finally {
            storedIdentity.close()
            storedDevice.close()
            reopenedStore.close()
        }
    }

    @Test
    fun persistsRecoveryRegistrationStateInSqlCipher() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val serverOrigin = "https://${UUID.randomUUID()}.invalid"
        val remoteUserId = "42"
        val identityRef =
            "jchat:identity:v1:ed25519-sha256:Vkdap1RjR0wChd9dvyvKtz2mUTWIOem3dIGy6rEHcIw"
        val store = SqlCipherChatStore(context)
        store.open()
        store.saveRecoveryState(
            serverOrigin = serverOrigin,
            remoteUserId = remoteUserId,
            identityRef = identityRef,
            status = "REGISTERED",
            keyId = "rk1:example",
            protocolVersion = 1,
            configuredAt = 1_893_456_000_000
        )
        store.close()

        val reopenedStore = SqlCipherChatStore(context)
        reopenedStore.open()
        val saved = requireNotNull(reopenedStore.recoveryState(serverOrigin, remoteUserId, identityRef))
        assertEquals("REGISTERED", saved.status)
        assertEquals("rk1:example", saved.keyId)
        assertEquals(1, saved.protocolVersion)
        assertEquals(1_893_456_000_000, saved.configuredAt)
        reopenedStore.close()
    }
}
