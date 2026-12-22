package com.example.jchat.data.local

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import net.zetetic.database.sqlcipher.SQLiteDatabase
import com.example.jchat.data.auth.IdentityKeyService
import com.example.jchat.data.auth.IdentityRef
import com.example.jchat.data.media.PrivateMediaFileManager
import com.example.jchat.data.local.AudioTransferMode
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
    fun operationIdMigrationBackfillsOldMessagesWithoutDeletingThem() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        System.loadLibrary("sqlcipher")
        val databaseFile = File(context.cacheDir, "operation-migration-${UUID.randomUUID()}.db")
        val database = SQLiteDatabase.openOrCreateDatabase(
            databaseFile,
            ByteArray(32) { 5 },
            null,
            null,
            null
        )
        try {
            database.execSQL(
                "CREATE TABLE messages(message_id TEXT PRIMARY KEY NOT NULL, plaintext TEXT NOT NULL)"
            )
            database.execSQL(
                "INSERT INTO messages(message_id, plaintext) VALUES ('old-message', 'contenido antiguo')"
            )

            migrateMessageOperationId(database)

            database.rawQuery(
                "SELECT operation_id, plaintext FROM messages WHERE message_id = 'old-message'",
                null
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("old-message", cursor.getString(0))
                assertEquals("contenido antiguo", cursor.getString(1))
            }
        } finally {
            database.close()
            databaseFile.delete()
        }
    }

    @Test
    fun persistsOperationIdAcrossReopenAndPendingRetry() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = SqlCipherChatStore(context)
        val serverOrigin = "https://${UUID.randomUUID()}.invalid"
        val accountId = UUID.randomUUID().toString()
        val messageId = UUID.randomUUID().toString()
        val operationId = UUID.randomUUID().toString()

        store.open()
        val conversationId = store.startDirectConversation(
            serverOrigin,
            "remote-user",
            "Contacto",
            accountId
        )
        assertTrue(
            store.saveMessage(
                messageId = messageId,
                operationId = operationId,
                conversationId = conversationId,
                senderIdentityRef = "local",
                createdAt = 1234L,
                plaintext = "mensaje",
                encryptedEnvelope = byteArrayOf(1),
                deliveryState = "PENDING",
                isMine = true
            )
        )
        assertEquals(
            operationId,
            store.pendingPackets().single { it.messageId == messageId }.operationId
        )
        store.close()

        val reopened = SqlCipherChatStore(context)
        reopened.open()
        val pending = reopened.pendingPackets().single { it.messageId == messageId }
        assertEquals(operationId, pending.operationId)
        assertFalse(
            reopened.saveMessage(
                messageId = UUID.randomUUID().toString(),
                operationId = operationId,
                conversationId = conversationId,
                senderIdentityRef = "local",
                createdAt = 1235L,
                plaintext = "duplicado",
                encryptedEnvelope = byteArrayOf(2),
                deliveryState = "PENDING",
                isMine = true
            )
        )
        reopened.close()
    }

    @Test
    fun deleteSelfConversationsRemovesTheirMessagesWithoutTouchingContactChats() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = SqlCipherChatStore(context)
        val serverOrigin = "https://${UUID.randomUUID()}.invalid"
        val accountId = UUID.randomUUID().toString()
        val identityId = UUID.randomUUID().toString()
        store.open()
        try {
            val selfConversationId = store.startDirectConversation(
                serverOrigin = serverOrigin,
                remoteUserId = "self-user",
                title = "Mis dispositivos",
                localAccountId = accountId,
                peerIdentityId = identityId
            )
            val contactConversationId = store.startDirectConversation(
                serverOrigin = serverOrigin,
                remoteUserId = "contact-user",
                title = "Contacto",
                localAccountId = accountId,
                peerIdentityId = UUID.randomUUID().toString()
            )
            val selfMessageId = UUID.randomUUID().toString()
            assertTrue(
                store.saveMessage(
                    messageId = selfMessageId,
                    conversationId = selfConversationId,
                    senderIdentityRef = "local",
                    createdAt = 1234L,
                    plaintext = "mensaje propio",
                    encryptedEnvelope = byteArrayOf(1),
                    deliveryState = "DELIVERED",
                    isMine = true
                )
            )

            assertEquals(
                listOf(selfConversationId),
                store.deleteSelfConversations(accountId, identityId)
            )
            assertTrue(store.conversations(accountId).none { it.id == selfConversationId })
            assertTrue(store.conversations(accountId).any { it.id == contactConversationId })
            assertTrue(store.messages(selfConversationId, accountId).isEmpty())
        } finally {
            store.close()
        }
    }

    @Test
    fun historySnapshotCapturesAccountScopedRowsAndPostCutoffChanges() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = SqlCipherChatStore(context)
        val serverOrigin = "https://${UUID.randomUUID()}.invalid"
        val accountId = UUID.randomUUID().toString()
        val otherAccountId = UUID.randomUUID().toString()
        store.open()
        val conversationId = store.startDirectConversation(
            serverOrigin,
            "remote-user",
            "Contacto",
            accountId
        )
        val firstMessageId = UUID.randomUUID().toString()
        val firstOperationId = UUID.randomUUID().toString()
        assertTrue(
            store.saveMessage(
                messageId = firstMessageId,
                operationId = firstOperationId,
                conversationId = conversationId,
                senderIdentityRef = "local",
                senderDeviceId = "android-1",
                createdAt = 100L,
                clientCreatedAt = 101L,
                senderSequence = 1L,
                plaintext = "antes del corte",
                encryptedEnvelope = byteArrayOf(1, 2, 3),
                deliveryState = "DELIVERED",
                isMine = true
            )
        )

        val localIdentityId = UUID.randomUUID().toString()
        val snapshot = store.exportHistorySnapshot(accountId, localIdentityId)
        assertEquals(localIdentityId, snapshot.localIdentityId)
        assertTrue(snapshot.snapshotCutoffCursor.toLong() >= 1L)
        assertEquals(listOf(conversationId), snapshot.conversations.map { it.conversationId })
        assertEquals(1, snapshot.messages.size)
        assertEquals(firstOperationId, snapshot.messages.single().operationId)
        assertEquals("AQID", snapshot.messages.single().payloadBase64)
        assertEquals(101L, snapshot.messages.single().clientCreatedAt)

        val secondMessageId = UUID.randomUUID().toString()
        val secondOperationId = UUID.randomUUID().toString()
        assertTrue(
            store.saveMessage(
                messageId = secondMessageId,
                operationId = secondOperationId,
                conversationId = conversationId,
                senderIdentityRef = "peer",
                senderDeviceId = "android-peer",
                createdAt = 200L,
                clientCreatedAt = 201L,
                senderSequence = 1L,
                plaintext = "después del corte",
                encryptedEnvelope = byteArrayOf(4, 5, 6),
                deliveryState = "DELIVERED",
                isMine = false
            )
        )
        assertEquals(
            listOf(secondOperationId),
            store.historyMessageChangesAfter(
                accountId,
                snapshot.snapshotCutoffCursor.toLong()
            ).map { it.operationId }
        )
        assertTrue(store.exportHistorySnapshot(otherAccountId, localIdentityId).messages.isEmpty())
        store.close()
    }

    @Test
    fun migratesOnlyVerifiedLegacyConversationAndPreservesMessageState() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = SqlCipherChatStore(context)
        val serverOrigin = "https://${UUID.randomUUID()}.invalid"
        val accountId = UUID.randomUUID().toString()
        val localIdentityRef = IdentityRef.fromPublicKey(ByteArray(32) { 1 })
        val peerIdentityRef = IdentityRef.fromPublicKey(ByteArray(32) { 2 })
        val legacyConversationId = UUID.randomUUID().toString()
        val messageId = UUID.randomUUID().toString()
        val canonicalId = IdentityRef.directConversationId(
            serverOrigin,
            localIdentityRef,
            peerIdentityRef
        )

        store.open()
        store.saveServer(serverOrigin, null, null)
        store.saveConversation(
            conversationId = legacyConversationId,
            routeServerOrigin = serverOrigin,
            kind = "DIRECT",
            title = "Contacto",
            remoteUserId = "remote-user",
            localAccountId = accountId
        )
        store.saveConversationMember(legacyConversationId, localIdentityRef, serverOrigin)
        store.saveConversationMember(legacyConversationId, peerIdentityRef, serverOrigin)
        store.saveMessage(
            messageId = messageId,
            conversationId = legacyConversationId,
            senderIdentityRef = peerIdentityRef,
            createdAt = 1234L,
            plaintext = "mensaje histórico",
            encryptedEnvelope = byteArrayOf(1),
            deliveryState = "DELIVERED",
            isMine = false
        )
        store.markMessageRead(messageId, 5678L)

        val issues = store.migrateLegacyDirectConversations(
            serverOrigin,
            accountId,
            "remote-user",
            localIdentityRef,
            peerIdentityRef
        )

        assertTrue(issues.isEmpty())
        assertEquals(canonicalId, store.conversationIdForMessage(messageId))
        val migratedMessage = store.messages(canonicalId, accountId).single()
        assertEquals("mensaje histórico", migratedMessage.plaintext)
        assertEquals("DELIVERED", migratedMessage.deliveryState)
        assertEquals(5678L, migratedMessage.readAt)
        assertEquals(listOf(canonicalId), store.conversations(accountId).map { it.id })
        store.close()
    }

    @Test
    fun mergesVerifiedLegacyConversationIntoExistingCanonicalConversation() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = SqlCipherChatStore(context)
        val serverOrigin = "https://${UUID.randomUUID()}.invalid"
        val accountId = UUID.randomUUID().toString()
        val localIdentityRef = IdentityRef.fromPublicKey(ByteArray(32) { 6 })
        val peerIdentityRef = IdentityRef.fromPublicKey(ByteArray(32) { 7 })
        val legacyConversationId = UUID.randomUUID().toString()
        val canonicalId = IdentityRef.directConversationId(
            serverOrigin,
            localIdentityRef,
            peerIdentityRef
        )
        val legacyMessageId = UUID.randomUUID().toString()
        val canonicalMessageId = UUID.randomUUID().toString()

        store.open()
        store.saveServer(serverOrigin, null, null)
        listOf(legacyConversationId, canonicalId).forEach { id ->
            store.saveConversation(
                conversationId = id,
                routeServerOrigin = serverOrigin,
                kind = "DIRECT",
                title = "Contacto",
                remoteUserId = "remote-user",
                localAccountId = accountId
            )
            store.saveConversationMember(id, localIdentityRef, serverOrigin)
            store.saveConversationMember(id, peerIdentityRef, serverOrigin)
        }
        store.saveMessage(
            messageId = legacyMessageId,
            conversationId = legacyConversationId,
            senderIdentityRef = peerIdentityRef,
            createdAt = 1234L,
            plaintext = "mensaje antiguo",
            encryptedEnvelope = byteArrayOf(1),
            deliveryState = "DELIVERED",
            isMine = false
        )
        store.saveMessage(
            messageId = canonicalMessageId,
            conversationId = canonicalId,
            senderIdentityRef = peerIdentityRef,
            createdAt = 2345L,
            plaintext = "mensaje canónico",
            encryptedEnvelope = byteArrayOf(2),
            deliveryState = "SENT",
            isMine = true
        )

        val issues = store.migrateLegacyDirectConversations(
            serverOrigin,
            accountId,
            "remote-user",
            localIdentityRef,
            peerIdentityRef
        )

        assertTrue(issues.isEmpty())
        assertEquals(
            setOf(legacyMessageId, canonicalMessageId),
            store.messages(canonicalId, accountId).map { it.id }.toSet()
        )
        assertEquals(
            setOf("DELIVERED", "SENT"),
            store.messages(canonicalId, accountId).map { it.deliveryState }.toSet()
        )
        assertEquals(listOf(canonicalId), store.conversations(accountId).map { it.id })
        store.close()
    }

    @Test
    fun leavesLegacyConversationUnchangedWhenParticipantsCannotBeProven() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = SqlCipherChatStore(context)
        val serverOrigin = "https://${UUID.randomUUID()}.invalid"
        val accountId = UUID.randomUUID().toString()
        val localIdentityRef = IdentityRef.fromPublicKey(ByteArray(32) { 3 })
        val peerIdentityRef = IdentityRef.fromPublicKey(ByteArray(32) { 4 })
        val legacyConversationId = UUID.randomUUID().toString()

        store.open()
        store.saveServer(serverOrigin, null, null)
        store.saveConversation(
            conversationId = legacyConversationId,
            routeServerOrigin = serverOrigin,
            kind = "DIRECT",
            title = "Sin participantes verificables",
            remoteUserId = "remote-user",
            localAccountId = accountId
        )
        val issues = store.migrateLegacyDirectConversations(
            serverOrigin,
            accountId,
            "remote-user",
            localIdentityRef,
            peerIdentityRef
        )

        assertEquals(1, issues.size)
        assertEquals(legacyConversationId, issues.single().conversationId)
        assertEquals(
            listOf(legacyConversationId),
            store.conversations(accountId).map { it.id }
        )
        store.close()
    }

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
        val firstId = store.startDirectConversation(serverOrigin, "42", "Nombre Apellido")
        val secondId = store.startDirectConversation(
            serverOrigin,
            "42",
            "Nombre Apellido actualizado"
        )
        val conversation = store.conversations().single { it.id == firstId }

        assertEquals(firstId, secondId)
        assertEquals("Contacto", conversation.title)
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
    fun keepsPublicUsernameAndLocalContactNameScopedToTheAccount() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = SqlCipherChatStore(context)
        val serverOrigin = "https://${UUID.randomUUID()}.invalid"
        store.open()
        try {
            val accountAConversation = store.startDirectConversation(
                serverOrigin = serverOrigin,
                remoteUserId = "42",
                title = "Contacto #42",
                localAccountId = "account-a"
            )
            store.saveContact(
                identityRef = "peer-identity-ref",
                serverOrigin = serverOrigin,
                remoteUserId = "42",
                email = "persona@example.com",
                displayName = "Nombre Apellido"
            )
            store.startDirectConversation(
                serverOrigin = serverOrigin,
                remoteUserId = "42",
                title = "Contacto #42",
                localAccountId = "account-b"
            )
            listOf("account-a", "account-b").forEach { accountId ->
                store.saveContactProfile(
                    localAccountId = accountId,
                    serverOrigin = serverOrigin,
                    remoteUserId = "42",
                    username = "nombre_usuario",
                    email = "persona@example.com"
                )
            }

            store.saveLocalContactName(
                localAccountId = "account-a",
                serverOrigin = serverOrigin,
                remoteUserId = "42",
                localName = "Margarita"
            )

            val accountA = store.conversations("account-a").single()
            val accountB = store.conversations("account-b").single()
            assertEquals(accountAConversation, accountA.id)
            assertEquals("Margarita", accountA.title)
            assertEquals("~ nombre_usuario", accountB.title)
            assertEquals("nombre_usuario", accountA.peerUsername)
            assertEquals("persona@example.com", accountA.peerEmail)
            assertEquals("Margarita", accountA.localContactName)
            assertNull(accountB.localContactName)

            assertTrue(
                store.updateContactUsername(
                    localAccountId = "account-a",
                    serverOrigin = serverOrigin,
                    remoteUserId = "42",
                    contactIdentityRef = "peer-identity-ref",
                    username = "nombre_actualizado",
                    updatedAt = 1234L
                )
            )
            val updated = store.conversations("account-a").single()
            assertEquals("Margarita", updated.title)
            assertEquals("nombre_actualizado", updated.peerUsername)
            assertTrue(
                !store.updateContactUsername(
                    localAccountId = "account-a",
                    serverOrigin = serverOrigin,
                    remoteUserId = "42",
                    contactIdentityRef = "peer-identity-ref",
                    username = "nombre_antiguo",
                    updatedAt = 1233L
                )
            )
            store.saveLocalContactName(
                "account-a",
                serverOrigin,
                "42",
                null
            )
            assertEquals("~ nombre_actualizado", store.conversations("account-a").single().title)
        } finally {
            store.close()
        }
    }

    @Test
    fun persistsCallRulesPerAccountAndBlockClearsPermission() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = SqlCipherChatStore(context)
        val serverOrigin = "https://${UUID.randomUUID()}.invalid"
        val ownerIdentityId = UUID.randomUUID().toString()
        val peerIdentityId = UUID.randomUUID().toString()

        store.open()
        store.saveServer(serverOrigin, null, null)
        assertNull(
            store.callAccessRule(
                serverOrigin,
                "account-a",
                ownerIdentityId,
                peerIdentityId
            )
        )

        store.authorizeCallPeer(
            serverOrigin,
            "account-a",
            ownerIdentityId,
            peerIdentityId
        )
        assertTrue(
            requireNotNull(
                store.callAccessRule(
                    serverOrigin,
                    "account-a",
                    ownerIdentityId,
                    peerIdentityId
                )
            ).canCall
        )
        assertNull(
            store.callAccessRule(
                serverOrigin,
                "account-b",
                ownerIdentityId,
                peerIdentityId
            )
        )
        assertEquals(
            peerIdentityId,
            store.callAccessRules(serverOrigin, "account-a", ownerIdentityId)
                .single().peerIdentityId
        )
        store.close()

        val reopened = SqlCipherChatStore(context)
        reopened.open()
        reopened.blockCallPeer(
            serverOrigin,
            "account-a",
            ownerIdentityId,
            peerIdentityId
        )
        val blocked = requireNotNull(
            reopened.callAccessRule(
                serverOrigin,
                "account-a",
                ownerIdentityId,
                peerIdentityId
            )
        )
        assertTrue(blocked.blocked)
        assertFalse(blocked.allowed)
        assertFalse(blocked.canCall)

        var blockedGrantRejected = false
        try {
            reopened.authorizeCallPeer(
                serverOrigin,
                "account-a",
                ownerIdentityId,
                peerIdentityId
            )
        } catch (_: IllegalStateException) {
            blockedGrantRejected = true
        }
        assertTrue(blockedGrantRejected)

        reopened.unblockCallPeer(
            serverOrigin,
            "account-a",
            ownerIdentityId,
            peerIdentityId
        )
        assertNull(
            reopened.callAccessRule(
                serverOrigin,
                "account-a",
                ownerIdentityId,
                peerIdentityId
            )
        )
        reopened.close()
    }

    @Test
    fun persistsFileTransferMetadataAndChunkProgressPerAccountAndServer() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = SqlCipherChatStore(context)
        val server = "https://${UUID.randomUUID()}.invalid"
        val transferId = UUID.randomUUID().toString()

        store.open()
        val conversationId = store.startDirectConversation(server, "remote", "Contacto", "account-a")
        val now = System.currentTimeMillis()
        val transfer = LocalFileTransfer(
            transferId = transferId,
            serverOrigin = server,
            localAccountId = "account-a",
            conversationId = conversationId,
            remoteIdentityId = UUID.randomUUID().toString(),
            remoteDeviceId = UUID.randomUUID().toString(),
            fileName = "archivo.pdf",
            mimeType = "application/pdf",
            fileSize = 42,
            totalChunks = 1,
            chunkSize = 262144,
            fileSha256 = "a".repeat(64),
            direction = "SEND",
            state = "PENDING",
            privatePath = "$transferId.source",
            createdAt = now,
            updatedAt = now
        )

        store.saveFileTransfer(transfer)
        store.saveFileTransferChunk(transferId, 0, "b".repeat(64))

        assertEquals(transferId, store.fileTransfers(server, "account-a", conversationId).single().transferId)
        assertEquals(listOf(0), store.fileTransferChunks(transferId))
        assertTrue(store.fileTransfers(server, "account-b").isEmpty())
        assertTrue(store.fileTransfers("https://other.invalid", "account-a").isEmpty())
        store.close()
    }

    @Test
    fun persistsAudioMetadataAndZipPreferencePerConversation() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = SqlCipherChatStore(context)
        val server = "https://${UUID.randomUUID()}.invalid"
        val transferId = UUID.randomUUID().toString()

        store.open()
        val conversationId = store.startDirectConversation(server, "remote", "Contacto", "audio-account")
        val now = System.currentTimeMillis()
        store.updateConversationSettings(
            conversationId,
            ConversationSettings(
                e2eeEnabled = false,
                notificationsEnabled = true,
                notificationSoundUri = null,
                vibrationEnabled = true,
                persistenceMode = MessagePersistenceMode.NONE,
                audioTransferMode = AudioTransferMode.ZIP
            )
        )
        store.saveFileTransfer(
            LocalFileTransfer(
                transferId = transferId,
                serverOrigin = server,
                localAccountId = "audio-account",
                conversationId = conversationId,
                remoteIdentityId = UUID.randomUUID().toString(),
                remoteDeviceId = UUID.randomUUID().toString(),
                fileName = "song.mp3",
                mimeType = "audio/mpeg",
                fileSize = 42,
                totalChunks = 1,
                chunkSize = 262144,
                fileSha256 = "a".repeat(64),
                direction = "SEND",
                state = "COMPLETE",
                privatePath = "$transferId.source",
                createdAt = now,
                updatedAt = now,
                audioFilePath = "$transferId.source",
                audioFileSize = 42,
                audioDurationMs = 12_345,
                audioBitrate = 128_000,
                audioSampleRate = 44_100,
                audioChannelCount = 2,
                audioFileSha256 = "a".repeat(64)
            )
        )
        store.close()

        val reopened = SqlCipherChatStore(context)
        reopened.open()
        val savedConversation = reopened.conversations("audio-account")
            .single { it.id == conversationId }
        val savedTransfer = reopened.fileTransfers(server, "audio-account", conversationId).single()

        assertEquals(AudioTransferMode.ZIP, savedConversation.audioTransferMode)
        assertEquals(12_345L, savedTransfer.audioDurationMs)
        assertEquals(128_000, savedTransfer.audioBitrate)
        assertEquals(44_100, savedTransfer.audioSampleRate)
        assertEquals(2, savedTransfer.audioChannelCount)
        assertEquals("$transferId.source", savedTransfer.audioFilePath)
        reopened.close()
    }

    @Test
    fun resolvesDeletionConversationByPeerIdentityWhenLocalConversationIdsDiffer() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = SqlCipherChatStore(context)
        val suffix = UUID.randomUUID().toString()
        val serverOrigin = "https://$suffix.invalid"
        val senderIdentityId = "sender-identity-$suffix"
        val recipientIdentityId = "recipient-identity-$suffix"

        store.open()
        val senderConversationId = store.startDirectConversation(
            serverOrigin = serverOrigin,
            remoteUserId = "recipient-user-$suffix",
            title = "Recipient",
            localAccountId = "sender-account-$suffix",
            peerIdentityId = recipientIdentityId
        )
        val recipientConversationId = store.startDirectConversation(
            serverOrigin = serverOrigin,
            remoteUserId = "sender-user-$suffix",
            title = "Sender",
            localAccountId = "recipient-account-$suffix",
            peerIdentityId = senderIdentityId
        )

        assertNotEquals(senderConversationId, recipientConversationId)
        assertEquals(
            recipientConversationId,
            store.conversationForPeerIdentity(
                "recipient-account-$suffix",
                senderIdentityId
            )?.id
        )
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
    fun deletesOnlySelectedImageMessagesForTheRequestedLocalAccount() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = SqlCipherChatStore(context)
        val suffix = UUID.randomUUID().toString()
        val serverOrigin = "https://$suffix.invalid"
        val accountAConversation = "account-a-$suffix"
        val accountBConversation = "account-b-$suffix"
        val selectedMessageId = "selected-$suffix"
        val remainingMessageId = "remaining-$suffix"
        val otherAccountMessageId = "other-account-$suffix"
        val imagePayload = ChatMessagePayload.encodeImage(byteArrayOf(1, 2, 3, 4))

        store.open()
        store.saveServer(serverOrigin, "server-$suffix", null)
        store.saveConversation(
            accountAConversation,
            serverOrigin,
            "DIRECT",
            "Account A",
            localAccountId = "account-a"
        )
        store.saveConversation(
            accountBConversation,
            serverOrigin,
            "DIRECT",
            "Account B",
            localAccountId = "account-b"
        )
        listOf(
            Triple(selectedMessageId, accountAConversation, "account-a"),
            Triple(remainingMessageId, accountAConversation, "account-a"),
            Triple(otherAccountMessageId, accountBConversation, "account-b")
        ).forEach { (messageId, conversationId, _) ->
            store.saveMessage(
                messageId = messageId,
                conversationId = conversationId,
                senderIdentityRef = "identity-$suffix",
                createdAt = System.currentTimeMillis(),
                plaintext = ChatMessagePayload.IMAGE_PLACEHOLDER,
                encryptedEnvelope = imagePayload,
                deliveryState = "QUEUED",
                isMine = true
            )
        }

        assertEquals(
            imagePayload.size - "JCHAT_IMAGE_V1\n".toByteArray(Charsets.US_ASCII).size,
            store.imageAttachments(accountAConversation, "account-a").first().sizeBytes.toInt()
        )
        store.deleteImageMessages(
            accountAConversation,
            listOf(selectedMessageId),
            "account-a"
        )

        assertEquals(
            setOf(remainingMessageId),
            store.messages(accountAConversation, "account-a").map { it.id }.toSet()
        )
        val pendingMessageIds = store.pendingPackets().map { it.messageId }
        assertFalse(pendingMessageIds.contains(selectedMessageId))
        assertTrue(pendingMessageIds.contains(remainingMessageId))
        assertTrue(pendingMessageIds.contains(otherAccountMessageId))
        assertEquals(
            listOf(otherAccountMessageId),
            store.messages(accountBConversation, "account-b").map { it.id }
        )
        store.close()
    }

    @Test
    fun replacesDeletedMessageContentLocallyAndDoesNotRestoreItOnDuplicateDelivery() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = SqlCipherChatStore(context)
        val suffix = UUID.randomUUID().toString()
        val serverOrigin = "https://$suffix.invalid"
        val conversationId = "deletion-conversation-$suffix"
        val messageId = "deletion-message-$suffix"
        val accountId = "deletion-account-$suffix"
        val sentAt = System.currentTimeMillis()

        store.open()
        store.saveServer(serverOrigin, "server-$suffix", null)
        store.saveConversation(
            conversationId,
            serverOrigin,
            "DIRECT",
            "Contacto",
            peerIdentityId = "peer-$suffix",
            localAccountId = accountId
        )
        store.saveMessage(
            messageId = messageId,
            conversationId = conversationId,
            senderIdentityRef = "local",
            senderDeviceId = "device-$suffix",
            createdAt = sentAt,
            plaintext = "contenido privado",
            encryptedEnvelope = "contenido privado".toByteArray(),
            deliveryState = "SENT",
            isMine = true,
            clientCreatedAt = sentAt
        )

        store.applyMessageDeletion(
            messageId = messageId,
            conversationId = conversationId,
            localAccountId = accountId,
            senderIdentityId = "identity-$suffix",
            senderDeviceId = "device-$suffix",
            clientCreatedAt = sentAt,
            deletedAt = sentAt + 1,
            isMine = true
        )

        val deletedMessage = store.messages(conversationId, accountId).single()
        assertEquals("Este mensaje fue eliminado", deletedMessage.plaintext)
        assertTrue(deletedMessage.isDeletedForEveryone)
        assertTrue(store.isMessageMarkedDeleted(messageId))
        assertFalse(
            store.saveMessage(
                messageId = messageId,
                conversationId = conversationId,
                senderIdentityRef = "local",
                senderDeviceId = "device-$suffix",
                createdAt = sentAt,
                plaintext = "contenido privado",
                encryptedEnvelope = "contenido privado".toByteArray(),
                deliveryState = "DELIVERED",
                isMine = true,
                clientCreatedAt = sentAt
            )
        )
        assertEquals(
            "Este mensaje fue eliminado",
            store.messages(conversationId, accountId).single().plaintext
        )
        store.close()
    }

    @Test
    fun appliesRemoteDeletionToReceivedMessageUsingTheSenderIdentity() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = SqlCipherChatStore(context)
        val suffix = UUID.randomUUID().toString()
        val serverOrigin = "https://$suffix.invalid"
        val accountId = "receiver-account-$suffix"
        val conversationId = "receiver-conversation-$suffix"
        val messageId = "received-message-$suffix"
        val senderIdentityId = "sender-identity-$suffix"
        val sentAt = System.currentTimeMillis()

        store.open()
        store.saveServer(serverOrigin, "server-$suffix", null)
        store.saveConversation(
            conversationId,
            serverOrigin,
            "DIRECT",
            "Remitente",
            peerIdentityId = senderIdentityId,
            localAccountId = accountId
        )
        store.saveMessage(
            messageId = messageId,
            conversationId = conversationId,
            senderIdentityRef = senderIdentityId,
            senderDeviceId = "sender-device-$suffix",
            createdAt = sentAt,
            plaintext = "contenido recibido",
            encryptedEnvelope = byteArrayOf(1, 2, 3),
            deliveryState = "DELIVERED",
            isMine = false,
            clientCreatedAt = sentAt
        )

        store.applyMessageDeletion(
            messageId = messageId,
            conversationId = conversationId,
            localAccountId = accountId,
            senderIdentityId = senderIdentityId,
            senderDeviceId = "sender-device-$suffix",
            clientCreatedAt = sentAt,
            deletedAt = sentAt + 1,
            isMine = false
        )

        val deletedMessage = store.messages(conversationId, accountId).single()
        assertEquals("Este mensaje fue eliminado", deletedMessage.plaintext)
        assertTrue(deletedMessage.isDeletedForEveryone)
        assertTrue(store.isMessageMarkedDeleted(messageId))
        store.close()
    }

    @Test
    fun migratesLegacyDeletionTableWithRequiredEventId() {
        val database = SQLiteDatabase.create(null)
        val messageId = "legacy-message-${UUID.randomUUID()}"
        database.execSQL(
            """
            CREATE TABLE remote_message_deletions (
                event_id TEXT NOT NULL,
                message_id TEXT PRIMARY KEY NOT NULL,
                sender_identity_id TEXT NOT NULL,
                client_created_at INTEGER NOT NULL,
                deleted_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        database.execSQL(
            """
            INSERT INTO remote_message_deletions (
                event_id, message_id, sender_identity_id, client_created_at, deleted_at
            ) VALUES (?, ?, ?, ?, ?)
            """.trimIndent(),
            arrayOf<Any?>("legacy-event", messageId, "sender-identity", 100L, 200L)
        )

        migrateRemoteMessageDeletionEventId(database)

        val columns = database.rawQuery(
            "PRAGMA table_info(remote_message_deletions)",
            null
        ).use { cursor ->
            buildSet {
                while (cursor.moveToNext()) add(cursor.getString(1))
            }
        }
        assertFalse(columns.contains("event_id"))
        assertTrue(
            database.rawQuery(
                """
                SELECT 1 FROM remote_message_deletions
                WHERE message_id = ? AND sender_identity_id = ?
                  AND client_created_at = 100 AND deleted_at = 200
                """.trimIndent(),
                arrayOf(messageId, "sender-identity")
            ).use { cursor -> cursor.moveToFirst() }
        )
        database.execSQL(
            """
            INSERT INTO remote_message_deletions (
                message_id, sender_identity_id, client_created_at, deleted_at
            ) VALUES (?, ?, ?, ?)
            """.trimIndent(),
            arrayOf<Any?>("new-message", "sender-identity", 300L, 400L)
        )
        database.close()
    }

    @Test
    fun keepsStickerFilesReferencedLocallyAndScopedToServerAndAccount() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = SqlCipherChatStore(context)
        val suffix = UUID.randomUUID().toString()
        val serverOrigin = "https://$suffix.invalid"
        val otherServerOrigin = "https://other-$suffix.invalid"
        val conversationId = "sticker-conversation-$suffix"
        val otherServerConversationId = "sticker-other-server-$suffix"
        val messageId = "sticker-message-$suffix"
        val accountId = "sticker-account-$suffix"
        val imageBytes = byteArrayOf(1, 2, 3, 4)
        val image = StickerImage(
            bytes = imageBytes,
            width = 32,
            height = 32,
            format = "PNG",
            sha256 = ChatMessagePayload.sha256(imageBytes)
        )

        store.open()
        store.saveServer(serverOrigin, "server-$suffix", null)
        store.saveServer(otherServerOrigin, "other-server-$suffix", null)
        store.saveConversation(
            conversationId,
            serverOrigin,
            "DIRECT",
            "Sticker",
            localAccountId = accountId
        )
        store.saveConversation(
            otherServerConversationId,
            otherServerOrigin,
            "DIRECT",
            "Other server",
            localAccountId = accountId
        )
        val pack = store.getOrCreateDefaultStickerPack(conversationId, accountId)
        val stickerId = UUID.randomUUID().toString()
        val filePath = "packs/${pack.id}/$stickerId.png"
        val sticker = store.saveStickerAsset(
            conversationId,
            accountId,
            pack.id,
            stickerId,
            filePath,
            image
        )
        val stickerFiles = PrivateMediaFileManager(context)
        stickerFiles.savePackSticker(
            serverOrigin,
            accountId,
            pack.id,
            stickerId,
            imageBytes
        )
        val reference = ChatMessagePayload.stickerReference(stickerId)
        val inserted = store.saveMessage(
            messageId = messageId,
            conversationId = conversationId,
            senderIdentityRef = "local",
            createdAt = System.currentTimeMillis(),
            plaintext = ChatMessagePayload.STICKER_PLACEHOLDER,
            encryptedEnvelope = reference,
            pendingEnvelope = reference,
            deliveryState = "PENDING",
            isMine = true,
            stickerAttachment = StoredMessageSticker(
                messageId = messageId,
                serverOrigin = serverOrigin,
                localAccountId = accountId,
                filePath = sticker.filePath,
                format = sticker.format,
                width = sticker.width,
                height = sticker.height,
                sha256 = sticker.sha256,
                sizeBytes = sticker.sizeBytes,
                stickerId = sticker.id
            )
        )

        store.close()
        val reopenedStore = SqlCipherChatStore(context)
        reopenedStore.open()
        assertTrue(inserted)
        assertEquals(
            stickerId,
            reopenedStore.stickersForConversation(conversationId, accountId).single().id
        )
        assertTrue(reopenedStore.stickersForConversation(conversationId, "another-account").isEmpty())
        assertTrue(
            reopenedStore.stickersForConversation(otherServerConversationId, accountId).isEmpty()
        )
        assertEquals(filePath, reopenedStore.messageSticker(messageId, accountId)?.filePath)
        assertEquals(
            imageBytes.toList(),
            stickerFiles.readSticker(serverOrigin, accountId, filePath).toList()
        )
        assertNull(runCatching {
            stickerFiles.readSticker(otherServerOrigin, accountId, filePath)
        }.getOrNull())
        assertEquals(
            reference.toList(),
            reopenedStore.pendingPackets().single { it.messageId == messageId }
                .encryptedEnvelope.toList()
        )
        stickerFiles.deleteSticker(serverOrigin, accountId, filePath)
        reopenedStore.close()
    }

    @Test
    fun persistsGifAssetsAndMessageReferencesWithinAccountAndServerScope() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = SqlCipherChatStore(context)
        val suffix = UUID.randomUUID().toString()
        val accountId = "account-$suffix"
        val serverOrigin = "https://$suffix.invalid"
        val otherServerOrigin = "https://other-$suffix.invalid"
        val conversationId = "conversation-$suffix"
        val otherServerConversationId = "other-conversation-$suffix"
        val gifId = UUID.randomUUID().toString()
        val messageId = "gif-message-$suffix"
        val bytes = byteArrayOf(
            0x47, 0x49, 0x46, 0x38, 0x39, 0x61, 0x01, 0x00, 0x01, 0x00, 0x3b
        )
        val image = GifImage(bytes, 1, 1, ChatMessagePayload.sha256(bytes))

        store.open()
        store.saveServer(serverOrigin, "server-$suffix", null)
        store.saveServer(otherServerOrigin, "other-server-$suffix", null)
        store.saveConversation(
            conversationId,
            serverOrigin,
            "DIRECT",
            "GIF",
            localAccountId = accountId
        )
        store.saveConversation(
            otherServerConversationId,
            otherServerOrigin,
            "DIRECT",
            "Other server",
            localAccountId = accountId
        )
        val mediaFiles = PrivateMediaFileManager(context)
        val filePath = mediaFiles.saveGif(serverOrigin, accountId, gifId, bytes)
        val gif = store.saveGifAsset(conversationId, accountId, gifId, filePath, image)
        val reference = ChatMessagePayload.gifReference(gifId)
        store.saveMessage(
            messageId = messageId,
            conversationId = conversationId,
            senderIdentityRef = "local",
            createdAt = System.currentTimeMillis(),
            plaintext = ChatMessagePayload.GIF_PLACEHOLDER,
            encryptedEnvelope = reference,
            pendingEnvelope = reference,
            deliveryState = "PENDING",
            isMine = true,
            gifAttachment = StoredMessageGif(
                messageId = messageId,
                serverOrigin = serverOrigin,
                localAccountId = accountId,
                filePath = gif.filePath,
                width = gif.width,
                height = gif.height,
                sha256 = gif.sha256,
                sizeBytes = gif.sizeBytes,
                gifId = gif.id
            )
        )

        assertEquals(gifId, store.gifsForConversation(conversationId, accountId).single().id)
        assertTrue(store.gifsForConversation(conversationId, "another-account").isEmpty())
        assertTrue(store.gifsForConversation(otherServerConversationId, accountId).isEmpty())
        assertEquals(filePath, store.messageGif(messageId, accountId)?.filePath)
        assertEquals(bytes.toList(), mediaFiles.readGif(serverOrigin, accountId, filePath).toList())
        assertNull(runCatching {
            mediaFiles.readGif(otherServerOrigin, accountId, filePath)
        }.getOrNull())
        assertEquals(
            reference.toList(),
            store.pendingPackets().single { it.messageId == messageId }.encryptedEnvelope.toList()
        )

        mediaFiles.deleteGif(serverOrigin, accountId, filePath)
        store.close()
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
