package com.example.jchat.data.local

import android.content.ContentValues
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import net.zetetic.database.sqlcipher.SQLiteDatabase
import java.security.KeyStore
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class SqlCipherChatStore(context: Context) : AutoCloseable {
    private val appContext = context.applicationContext
    private val keyPreferences = appContext.getSharedPreferences(KEY_PREFERENCES, Context.MODE_PRIVATE)
    @Volatile
    private var database: SQLiteDatabase? = null

    fun open() {
        if (database != null) return
        synchronized(this) {
            if (database != null) return
            System.loadLibrary("sqlcipher")
            val databaseFile = appContext.getDatabasePath(DATABASE_NAME)
            databaseFile.parentFile?.let { parent ->
                if (!parent.exists() && !parent.mkdirs()) {
                    throw IllegalStateException("No se pudo crear el directorio de la base local.")
                }
            }
            val opened = SQLiteDatabase.openOrCreateDatabase(
                databaseFile,
                passphrase(),
                null,
                null,
                null
            )
            try {
                opened.execSQL("PRAGMA foreign_keys = ON")
                opened.execSQL("PRAGMA cipher_memory_security = ON")
                migrate(opened)
                database = opened
            } catch (exception: Exception) {
                opened.close()
                throw exception
            }
        }
    }

    private fun ensureServer(serverOrigin: String) {
        val values = ContentValues().apply {
            put("server_origin", serverOrigin)
            put("created_at", System.currentTimeMillis())
        }
        requireDatabase().insertWithOnConflict(
            "servers",
            null,
            values,
            SQLiteDatabase.CONFLICT_IGNORE
        )
    }

    fun saveServer(serverOrigin: String, serverId: String?, identityFingerprint: String?) {
        val values = ContentValues().apply {
            put("server_origin", serverOrigin)
            put("server_id", serverId)
            put("identity_fingerprint", identityFingerprint)
            put("created_at", System.currentTimeMillis())
        }
        upsert("servers", values, "server_origin = ?", arrayOf(serverOrigin))
    }

    fun saveAccount(
        serverOrigin: String,
        remoteUserId: String,
        verifiedEmail: String,
        identityRef: String?
    ) {
        val values = ContentValues().apply {
            put("server_origin", serverOrigin)
            put("remote_user_id", remoteUserId)
            put("verified_email", verifiedEmail)
            put("identity_ref", identityRef)
        }
        upsert(
            "accounts",
            values,
            "server_origin = ? AND remote_user_id = ?",
            arrayOf(serverOrigin, remoteUserId)
        )
    }

    fun startDirectConversation(
        serverOrigin: String,
        remoteUserId: String,
        title: String
    ): String {
        val normalizedOrigin = serverOrigin.trimEnd('/')
        require(normalizedOrigin.isNotBlank()) { "El servidor de la conversación es requerido." }
        require(remoteUserId.isNotBlank()) { "El usuario de la conversación es requerido." }
        require(title.isNotBlank()) { "El nombre del contacto es requerido." }

        val conversationId = UUID.nameUUIDFromBytes(
            "$normalizedOrigin\n$remoteUserId".toByteArray(Charsets.UTF_8)
        ).toString()
        ensureServer(normalizedOrigin)
        saveConversation(
            conversationId = conversationId,
            routeServerOrigin = normalizedOrigin,
            kind = "DIRECT",
            title = title.trim(),
            remoteUserId = remoteUserId
        )
        return conversationId
    }

    fun saveContact(
        identityRef: String,
        serverOrigin: String,
        remoteUserId: String,
        email: String,
        displayName: String
    ) {
        val values = ContentValues().apply {
            put("identity_ref", identityRef)
            put("server_origin", serverOrigin)
            put("remote_user_id", remoteUserId)
            put("email", email)
            put("display_name", displayName)
        }
        upsert(
            "contacts",
            values,
            "identity_ref = ? AND server_origin = ?",
            arrayOf(identityRef, serverOrigin)
        )
    }

    fun saveConversation(
        conversationId: String,
        routeServerOrigin: String,
        kind: String,
        title: String,
        lastActivityAt: Long = 0,
        remoteUserId: String? = null
    ) {
        require(kind == "DIRECT" || kind == "GROUP") { "Tipo de conversación no válido." }
        val values = ContentValues().apply {
            put("conversation_id", conversationId)
            put("route_server_origin", routeServerOrigin)
            put("kind", kind)
            put("title", title)
            remoteUserId?.let { put("peer_remote_user_id", it) }
            if (lastActivityAt > 0) put("last_activity_at", lastActivityAt)
        }
        upsert(
            "conversations",
            values,
            "conversation_id = ?",
            arrayOf(conversationId)
        )
    }

    fun saveMessage(
        messageId: String,
        conversationId: String,
        senderIdentityRef: String,
        createdAt: Long,
        plaintext: String,
        encryptedEnvelope: ByteArray,
        deliveryState: String,
        isMine: Boolean,
        encryptionMode: MessageEncryptionMode = MessageEncryptionMode.PLAINTEXT
    ) {
        require(encryptedEnvelope.isNotEmpty()) { "El mensaje debe tener un sobre E2EE." }
        require(deliveryState in DELIVERY_STATES) { "Estado de entrega no válido." }
        val database = requireDatabase()
        database.beginTransaction()
        try {
            val messageValues = ContentValues().apply {
                put("message_id", messageId)
                put("conversation_id", conversationId)
                put("sender_identity_ref", senderIdentityRef)
                put("created_at", createdAt)
                put("plaintext", plaintext)
                put("encrypted_envelope", encryptedEnvelope)
                put("delivery_state", deliveryState)
                put("sender_is_local", if (isMine) 1 else 0)
                put("encryption_mode", encryptionMode.databaseValue)
            }
            database.insertOrThrow("messages", null, messageValues)

            val routeCursor = database.rawQuery(
                "SELECT route_server_origin FROM conversations WHERE conversation_id = ?",
                arrayOf(conversationId)
            )
            val routeServerOrigin = routeCursor.use { cursor ->
                check(cursor.moveToFirst()) { "La conversación local no existe." }
                cursor.getString(0)
            }
            if (deliveryState == "QUEUED") {
                val pendingValues = ContentValues().apply {
                    put("message_id", messageId)
                    put("route_server_origin", routeServerOrigin)
                    put("encrypted_envelope", encryptedEnvelope)
                    put("created_at", createdAt)
                }
                database.insertOrThrow("pending_packets", null, pendingValues)
            }
            database.execSQL(
                "UPDATE conversations SET last_activity_at = ? WHERE conversation_id = ?",
                arrayOf<Any>(createdAt, conversationId)
            )
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
    }

    fun updateConversationSettings(conversationId: String, settings: ConversationSettings) {
        val values = ContentValues().apply {
            put("e2ee_enabled", if (settings.e2eeEnabled) 1 else 0)
            put("notifications_enabled", if (settings.notificationsEnabled) 1 else 0)
            put("notification_sound_uri", settings.notificationSoundUri)
            put("vibration_enabled", if (settings.vibrationEnabled) 1 else 0)
        }
        check(
            requireDatabase().update(
                "conversations",
                values,
                "conversation_id = ?",
                arrayOf(conversationId)
            ) == 1
        ) { "La conversación local no existe." }
    }

    fun saveConversationMember(conversationId: String, identityRef: String, serverOrigin: String) {
        val values = ContentValues().apply {
            put("conversation_id", conversationId)
            put("identity_ref", identityRef)
            put("server_origin", serverOrigin)
        }
        requireDatabase().insertWithOnConflict(
            "conversation_members",
            null,
            values,
            SQLiteDatabase.CONFLICT_IGNORE
        )
    }

    fun saveE2eeProviderState(
        providerId: String,
        stateKey: String,
        encryptedState: ByteArray,
        updatedAt: Long = System.currentTimeMillis()
    ) {
        require(encryptedState.isNotEmpty()) { "El estado E2EE no puede estar vacío." }
        val values = ContentValues().apply {
            put("provider_id", providerId)
            put("state_key", stateKey)
            put("encrypted_state", encryptedState)
            put("updated_at", updatedAt)
        }
        upsert(
            "e2ee_provider_state",
            values,
            "provider_id = ? AND state_key = ?",
            arrayOf(providerId, stateKey)
        )
    }

    fun updateDeliveryState(messageId: String, deliveryState: String) {
        require(deliveryState in DELIVERY_STATES) { "Estado de entrega no válido." }
        val database = requireDatabase()
        database.beginTransaction()
        try {
            val values = ContentValues().apply { put("delivery_state", deliveryState) }
            check(database.update("messages", values, "message_id = ?", arrayOf(messageId)) == 1) {
                "El mensaje local no existe."
            }
            if (deliveryState == "DELIVERED") {
                database.delete("pending_packets", "message_id = ?", arrayOf(messageId))
            }
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
    }

    fun conversations(): List<LocalConversation> {
        val cursor = requireDatabase().rawQuery(
            """
            SELECT c.conversation_id, c.title, c.kind, c.last_activity_at,
                   (SELECT m.plaintext FROM messages m
                    WHERE m.conversation_id = c.conversation_id
                    ORDER BY m.created_at DESC LIMIT 1) AS last_message,
                   c.peer_remote_user_id, c.e2ee_enabled, c.notifications_enabled,
                   c.notification_sound_uri, c.vibration_enabled
            FROM conversations c
            ORDER BY c.last_activity_at DESC
            """.trimIndent(),
            null
        )
        return cursor.use { rows ->
            buildList {
                while (rows.moveToNext()) {
                    add(
                        LocalConversation(
                            id = rows.getString(0),
                            title = rows.getString(1),
                            group = rows.getString(2) == "GROUP",
                            lastMessage = if (rows.isNull(4)) null else rows.getString(4),
                            lastActivityAt = rows.getLong(3),
                            remoteUserId = if (rows.isNull(5)) null else rows.getString(5),
                            e2eeEnabled = rows.getInt(6) == 1,
                            notificationsEnabled = rows.getInt(7) == 1,
                            notificationSoundUri = if (rows.isNull(8)) null else rows.getString(8),
                            vibrationEnabled = rows.getInt(9) == 1
                        )
                    )
                }
            }
        }
    }

    fun messages(conversationId: String): List<LocalMessage> {
        val cursor = requireDatabase().rawQuery(
            """
            SELECT message_id, sender_identity_ref, created_at, plaintext, delivery_state,
                   sender_is_local, encryption_mode
            FROM messages
            WHERE conversation_id = ?
            ORDER BY created_at
            """.trimIndent(),
            arrayOf(conversationId)
        )
        return cursor.use { rows ->
            buildList {
                while (rows.moveToNext()) {
                    add(
                        LocalMessage(
                            id = rows.getString(0),
                            senderIdentityRef = rows.getString(1),
                            createdAt = rows.getLong(2),
                            plaintext = rows.getString(3),
                            deliveryState = rows.getString(4),
                            isMine = rows.getInt(5) == 1,
                            encryptionMode = MessageEncryptionMode.fromDatabase(rows.getString(6))
                        )
                    )
                }
            }
        }
    }

    fun pendingPackets(): List<PendingPacket> {
        val cursor = requireDatabase().rawQuery(
            """
            SELECT message_id, route_server_origin, encrypted_envelope, created_at
            FROM pending_packets
            ORDER BY created_at
            """.trimIndent(),
            null
        )
        return cursor.use { rows ->
            buildList {
                while (rows.moveToNext()) {
                    add(
                        PendingPacket(
                            messageId = rows.getString(0),
                            routeServerOrigin = rows.getString(1),
                            encryptedEnvelope = rows.getBlob(2),
                            createdAt = rows.getLong(3)
                        )
                    )
                }
            }
        }
    }

    @Synchronized
    override fun close() {
        database?.close()
        database = null
    }

    private fun migrate(database: SQLiteDatabase) {
        when (database.version) {
            0 -> {
                database.beginTransaction()
                try {
                    SCHEMA.forEach(database::execSQL)
                    database.version = DATABASE_VERSION
                    database.setTransactionSuccessful()
                } finally {
                    database.endTransaction()
                }
            }
            1 -> {
                database.beginTransaction()
                try {
                    database.execSQL("ALTER TABLE conversations ADD COLUMN peer_remote_user_id TEXT")
                    addConversationSettings(database)
                    addMessageEncryptionMode(database)
                    database.version = DATABASE_VERSION
                    database.setTransactionSuccessful()
                } finally {
                    database.endTransaction()
                }
            }
            2 -> {
                database.beginTransaction()
                try {
                    addConversationSettings(database)
                    addMessageEncryptionMode(database)
                    database.version = DATABASE_VERSION
                    database.setTransactionSuccessful()
                } finally {
                    database.endTransaction()
                }
            }
            DATABASE_VERSION -> Unit
            else -> throw IllegalStateException("La base local requiere una migración compatible.")
        }
    }

    private fun addConversationSettings(database: SQLiteDatabase) {
        database.execSQL(
            "ALTER TABLE conversations ADD COLUMN e2ee_enabled INTEGER NOT NULL DEFAULT 0"
        )
        database.execSQL(
            "ALTER TABLE conversations ADD COLUMN notifications_enabled INTEGER NOT NULL DEFAULT 1"
        )
        database.execSQL("ALTER TABLE conversations ADD COLUMN notification_sound_uri TEXT")
        database.execSQL(
            "ALTER TABLE conversations ADD COLUMN vibration_enabled INTEGER NOT NULL DEFAULT 1"
        )
    }

    private fun addMessageEncryptionMode(database: SQLiteDatabase) {
        database.execSQL(
            "ALTER TABLE messages ADD COLUMN encryption_mode TEXT NOT NULL DEFAULT 'PLAINTEXT' "
                    + "CHECK (encryption_mode IN ('PLAINTEXT', 'E2EE'))"
        )
    }

    private fun requireDatabase(): SQLiteDatabase =
        checkNotNull(database) { "La base local cifrada no está abierta." }

    private fun upsert(
        table: String,
        values: ContentValues,
        whereClause: String,
        whereArgs: Array<String>
    ) {
        val database = requireDatabase()
        database.beginTransaction()
        try {
            if (database.update(table, values, whereClause, whereArgs) == 0) {
                database.insertOrThrow(table, null, values)
            }
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
    }

    private fun passphrase(): String {
        val stored = keyPreferences.getString(ENCRYPTED_KEY, null)
        if (stored != null) return decryptKey(stored)

        val key = ByteArray(KEY_SIZE).also(SecureRandom()::nextBytes)
        try {
            val encoded = Base64.encodeToString(key, Base64.NO_WRAP)
            val cipher = Cipher.getInstance(KEY_TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, wrappingKey())
            cipher.updateAAD(DATABASE_NAME.toByteArray(Charsets.UTF_8))
            val encrypted = cipher.iv + cipher.doFinal(encoded.toByteArray(Charsets.UTF_8))
            if (!keyPreferences.edit()
                    .putString(ENCRYPTED_KEY, Base64.encodeToString(encrypted, Base64.NO_WRAP))
                    .commit()
            ) {
                throw IllegalStateException("No se pudo proteger la clave de la base local.")
            }
            return encoded
        } finally {
            key.fill(0)
        }
    }

    private fun decryptKey(encoded: String): String {
        return try {
            val stored = Base64.decode(encoded, Base64.NO_WRAP)
            require(stored.size > IV_LENGTH) { "La clave local está dañada." }
            val cipher = Cipher.getInstance(KEY_TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                wrappingKey(),
                GCMParameterSpec(TAG_LENGTH_BITS, stored.copyOfRange(0, IV_LENGTH))
            )
            cipher.updateAAD(DATABASE_NAME.toByteArray(Charsets.UTF_8))
            cipher.doFinal(stored.copyOfRange(IV_LENGTH, stored.size)).toString(Charsets.UTF_8)
        } catch (exception: Exception) {
            throw IllegalStateException(
                "No se pudo recuperar la clave cifrada de la base local.",
                exception
            )
        }
    }

    private fun wrappingKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEY_STORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    private companion object {
        const val DATABASE_NAME = "jchat-local.db"
        const val DATABASE_VERSION = 3
        const val KEY_PREFERENCES = "jchat_local_database"
        const val ENCRYPTED_KEY = "wrapped_database_key"
        const val KEY_ALIAS = "jchat_local_database_key"
        const val ANDROID_KEY_STORE = "AndroidKeyStore"
        const val KEY_TRANSFORMATION = "AES/GCM/NoPadding"
        const val KEY_SIZE = 32
        const val IV_LENGTH = 12
        const val TAG_LENGTH_BITS = 128
        val DELIVERY_STATES = setOf("QUEUED", "SENT", "DELIVERED", "FAILED")

        val SCHEMA = listOf(
            """
            CREATE TABLE servers (
                server_origin TEXT PRIMARY KEY NOT NULL,
                server_id TEXT,
                identity_fingerprint TEXT,
                created_at INTEGER NOT NULL
            )
            """.trimIndent(),
            """
            CREATE TABLE accounts (
                server_origin TEXT NOT NULL REFERENCES servers(server_origin) ON DELETE CASCADE,
                remote_user_id TEXT NOT NULL,
                verified_email TEXT NOT NULL,
                identity_ref TEXT,
                PRIMARY KEY (server_origin, remote_user_id)
            )
            """.trimIndent(),
            """
            CREATE TABLE contacts (
                identity_ref TEXT NOT NULL,
                server_origin TEXT NOT NULL REFERENCES servers(server_origin) ON DELETE CASCADE,
                remote_user_id TEXT NOT NULL,
                email TEXT NOT NULL,
                display_name TEXT NOT NULL,
                PRIMARY KEY (identity_ref, server_origin)
            )
            """.trimIndent(),
            """
            CREATE TABLE conversations (
                conversation_id TEXT PRIMARY KEY NOT NULL,
                route_server_origin TEXT NOT NULL REFERENCES servers(server_origin),
                kind TEXT NOT NULL CHECK (kind IN ('DIRECT', 'GROUP')),
                title TEXT NOT NULL,
                last_activity_at INTEGER NOT NULL DEFAULT 0,
                peer_remote_user_id TEXT,
                e2ee_enabled INTEGER NOT NULL DEFAULT 0,
                notifications_enabled INTEGER NOT NULL DEFAULT 1,
                notification_sound_uri TEXT,
                vibration_enabled INTEGER NOT NULL DEFAULT 1
            )
            """.trimIndent(),
            """
            CREATE TABLE conversation_members (
                conversation_id TEXT NOT NULL REFERENCES conversations(conversation_id) ON DELETE CASCADE,
                identity_ref TEXT NOT NULL,
                server_origin TEXT NOT NULL REFERENCES servers(server_origin),
                PRIMARY KEY (conversation_id, identity_ref, server_origin)
            )
            """.trimIndent(),
            """
            CREATE TABLE messages (
                message_id TEXT PRIMARY KEY NOT NULL,
                conversation_id TEXT NOT NULL REFERENCES conversations(conversation_id) ON DELETE CASCADE,
                sender_identity_ref TEXT NOT NULL,
                sender_is_local INTEGER NOT NULL DEFAULT 0,
                created_at INTEGER NOT NULL,
                plaintext TEXT NOT NULL,
                encrypted_envelope BLOB NOT NULL,
                encryption_mode TEXT NOT NULL CHECK (encryption_mode IN ('PLAINTEXT', 'E2EE')),
                delivery_state TEXT NOT NULL CHECK (
                    delivery_state IN ('QUEUED', 'SENT', 'DELIVERED', 'FAILED')
                )
            )
            """.trimIndent(),
            """
            CREATE INDEX messages_conversation_time
            ON messages(conversation_id, created_at)
            """.trimIndent(),
            """
            CREATE TABLE pending_packets (
                message_id TEXT PRIMARY KEY NOT NULL REFERENCES messages(message_id) ON DELETE CASCADE,
                route_server_origin TEXT NOT NULL REFERENCES servers(server_origin),
                encrypted_envelope BLOB NOT NULL,
                created_at INTEGER NOT NULL,
                retry_after INTEGER
            )
            """.trimIndent(),
            """
            CREATE TABLE e2ee_provider_state (
                provider_id TEXT NOT NULL,
                state_key TEXT NOT NULL,
                encrypted_state BLOB NOT NULL,
                updated_at INTEGER NOT NULL,
                PRIMARY KEY (provider_id, state_key)
            )
            """.trimIndent()
        )
    }
}
