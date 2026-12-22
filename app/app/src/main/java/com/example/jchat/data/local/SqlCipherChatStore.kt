package com.example.jchat.data.local

import com.example.jchat.data.realtime.HistoryTransferProtocol
import android.content.ContentValues
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import net.zetetic.database.sqlcipher.SQLiteDatabase
import com.example.jchat.data.auth.DeviceKeyMaterial
import com.example.jchat.data.auth.IdentityKeyMaterial
import com.example.jchat.data.auth.IdentityRef
import java.security.KeyStore
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal fun migrateMessageOperationId(database: SQLiteDatabase) {
    val columns = database.rawQuery(
        "PRAGMA table_info(messages)",
        null
    ).use { cursor -> buildSet { while (cursor.moveToNext()) add(cursor.getString(1)) } }
    if ("operation_id" !in columns) {
        database.execSQL("ALTER TABLE messages ADD COLUMN operation_id TEXT NOT NULL DEFAULT ''")
    }
    database.execSQL("UPDATE messages SET operation_id = message_id WHERE operation_id = ''")
    database.execSQL(
        "CREATE UNIQUE INDEX IF NOT EXISTS messages_operation_id ON messages(operation_id)"
    )
}

internal fun migrateRemoteMessageDeletionEventId(database: SQLiteDatabase) {
    val columns = database.rawQuery(
        "PRAGMA table_info(remote_message_deletions)",
        null
    ).use { cursor ->
        buildSet {
            while (cursor.moveToNext()) add(cursor.getString(1))
        }
    }
    if ("event_id" !in columns) return

    val requiredColumns = setOf(
        "message_id",
        "sender_identity_id",
        "client_created_at",
        "deleted_at"
    )
    check(columns.containsAll(requiredColumns)) {
        "La tabla local de eliminaciones no contiene las columnas esperadas."
    }

    val ownsTransaction = !database.inTransaction()
    if (ownsTransaction) database.beginTransaction()
    try {
        database.execSQL("DROP TABLE IF EXISTS remote_message_deletions_rebuilt")
        database.execSQL(
            """
            CREATE TABLE remote_message_deletions_rebuilt (
                message_id TEXT PRIMARY KEY NOT NULL,
                sender_identity_id TEXT NOT NULL,
                client_created_at INTEGER NOT NULL,
                deleted_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        database.execSQL(
            """
            INSERT INTO remote_message_deletions_rebuilt (
                message_id, sender_identity_id, client_created_at, deleted_at
            )
            SELECT message_id, sender_identity_id, client_created_at, deleted_at
            FROM remote_message_deletions
            """.trimIndent()
        )
        database.execSQL("DROP TABLE remote_message_deletions")
        database.execSQL(
            "ALTER TABLE remote_message_deletions_rebuilt RENAME TO remote_message_deletions"
        )
        if (ownsTransaction) database.setTransactionSuccessful()
    } finally {
        if (ownsTransaction) database.endTransaction()
    }
}

class StoredIdentityKey internal constructor(
    val identityRef: String,
    val keyId: String,
    val publicKey: ByteArray,
    internal val privateSeed: ByteArray
) : AutoCloseable {
    override fun close() {
        privateSeed.fill(0)
    }
}

class StoredDeviceKey internal constructor(
    val identityRef: String,
    val keyId: String,
    val publicKey: ByteArray,
    val deviceId: String?,
    val status: String,
    internal val privateSeed: ByteArray
) : AutoCloseable {
    override fun close() {
        privateSeed.fill(0)
    }

}

class StoredIdentityCredentials internal constructor(
    val identityRef: String,
    val identityKeyId: String,
    val identityPublicKey: ByteArray,
    internal val identityPrivateSeed: ByteArray,
    val deviceKeyId: String,
    val devicePublicKey: ByteArray,
    internal val devicePrivateSeed: ByteArray
) : AutoCloseable {
    override fun close() {
        identityPrivateSeed.fill(0)
        devicePrivateSeed.fill(0)
    }
}

private data class ConversationMigrationRecord(
    val kind: String,
    val serverOrigin: String,
    val localAccountId: String,
    val remoteUserId: String?
)

data class LocalRecoveryState(
    val status: String,
    val keyId: String?,
    val protocolVersion: Int?,
    val configuredAt: Long?,
    val updatedAt: Long
)

data class ProfileAvatarContact(
    val identityRef: String,
    val serverOrigin: String,
    val remoteUserId: String,
    val displayName: String,
    val allowed: Boolean
)

data class ProfileAvatarContactDiscoveryDiagnostic(
    val conversationId: String,
    val conversationTitle: String,
    val serverOrigin: String,
    val remoteUserId: String?,
    val peerIdentityId: String?,
    val contactDisplayName: String?,
    val contactIdentityRef: String?,
    val profileContactExists: Boolean,
    val allowed: Boolean?
)

data class StoredProfileAvatarMetadata(
    val identityRef: String,
    val stateType: String,
    val version: Long,
    val stateHash: String,
    val payloadJson: String,
    val signature: String
)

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
        ensureServer(serverOrigin.trimEnd('/'))
        val values = ContentValues().apply {
            put("server_origin", serverOrigin.trimEnd('/'))
            put("remote_user_id", remoteUserId)
            put("verified_email", verifiedEmail)
            put("identity_ref", identityRef)
        }
        upsert(
            "accounts",
            values,
            "server_origin = ? AND remote_user_id = ?",
            arrayOf(serverOrigin.trimEnd('/'), remoteUserId)
        )
    }

    fun savePendingIdentityKeys(
        serverOrigin: String,
        remoteUserId: String,
        material: IdentityKeyMaterial
    ) {
        require(remoteUserId.isNotBlank()) { "La cuenta local del servidor es requerida." }
        require(IdentityRef.fromPublicKey(material.identityPublicKey) == material.identityRef) {
            "La clave pública no corresponde a la referencia de identidad."
        }
        val normalizedOrigin = serverOrigin.trimEnd('/')
        require(normalizedOrigin.isNotBlank()) { "El origen del servidor es requerido." }
        val database = requireDatabase()
        database.beginTransaction()
        try {
            ensureServer(normalizedOrigin)
            val existingIdentity = database.rawQuery(
                "SELECT identity_key_id, public_key FROM local_identity_keys WHERE identity_ref = ?",
                arrayOf(material.identityRef)
            ).use { cursor ->
                if (!cursor.moveToFirst()) null
                else cursor.getString(0) to cursor.getBlob(1)
            }
            if (existingIdentity == null) {
                val identityValues = ContentValues().apply {
                    put("identity_ref", material.identityRef)
                    put("identity_key_id", material.identityKeyId)
                    put("public_key", material.identityPublicKey)
                    put("private_seed", material.identityPrivateSeed)
                    put("created_at", System.currentTimeMillis())
                }
                database.insertOrThrow("local_identity_keys", null, identityValues)
            } else {
                require(existingIdentity.first == material.identityKeyId &&
                    existingIdentity.second.contentEquals(material.identityPublicKey)) {
                    "La referencia ya está asociada a otra clave local."
                }
            }

            val deviceValues = ContentValues().apply {
                put("device_key_id", material.deviceKeyId)
                put("identity_ref", material.identityRef)
                put("server_origin", normalizedOrigin)
                put("remote_user_id", remoteUserId)
                put("public_key", material.devicePublicKey)
                put("private_seed", material.devicePrivateSeed)
                put("status", "PENDING")
                put("created_at", System.currentTimeMillis())
            }
            database.insertOrThrow("local_device_keys", null, deviceValues)
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
    }

    fun identityKey(identityRef: String): StoredIdentityKey? {
        IdentityRef.validate(identityRef)
        return requireDatabase().rawQuery(
            "SELECT identity_key_id, public_key, private_seed FROM local_identity_keys WHERE identity_ref = ?",
            arrayOf(identityRef)
        ).use { cursor ->
            if (!cursor.moveToFirst()) null
            else StoredIdentityKey(
                identityRef = identityRef,
                keyId = cursor.getString(0),
                publicKey = cursor.getBlob(1),
                privateSeed = cursor.getBlob(2)
            )
        }
    }

    fun identityKeyId(identityRef: String): String? {
        IdentityRef.validate(identityRef)
        return requireDatabase().rawQuery(
            "SELECT identity_key_id FROM local_identity_keys WHERE identity_ref = ?",
            arrayOf(identityRef)
        ).use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }

    fun pendingDeviceKey(serverOrigin: String, remoteUserId: String, identityRef: String): StoredDeviceKey? {
        return deviceKeyWithStatus(serverOrigin, remoteUserId, identityRef, "PENDING")
    }

    fun pendingIdentityCredentials(serverOrigin: String, remoteUserId: String): StoredIdentityCredentials? =
        identityCredentialsWithStatus(serverOrigin, remoteUserId, null, "PENDING")

    fun activeIdentityCredentials(
        serverOrigin: String,
        remoteUserId: String,
        identityRef: String
    ): StoredIdentityCredentials? =
        identityCredentialsWithStatus(serverOrigin, remoteUserId, identityRef, "ACTIVE")

    private fun identityCredentialsWithStatus(
        serverOrigin: String,
        remoteUserId: String,
        identityRef: String?,
        status: String
    ): StoredIdentityCredentials? {
        val whereIdentity = if (identityRef == null) "" else "AND d.identity_ref = ?"
        val arguments = buildList {
            add(serverOrigin.trimEnd('/'))
            add(remoteUserId)
            add(status)
            if (identityRef != null) add(identityRef)
        }.toTypedArray()
        return requireDatabase().rawQuery(
            """
            SELECT d.identity_ref, i.identity_key_id, i.public_key, i.private_seed,
                   d.device_key_id, d.public_key, d.private_seed
            FROM local_device_keys d
            JOIN local_identity_keys i ON i.identity_ref = d.identity_ref
            WHERE d.server_origin = ? AND d.remote_user_id = ? AND d.status = ? $whereIdentity
            ORDER BY d.created_at DESC
            LIMIT 1
            """.trimIndent(),
            arguments
        ).use { cursor ->
            if (!cursor.moveToFirst()) null
            else StoredIdentityCredentials(
                identityRef = cursor.getString(0),
                identityKeyId = cursor.getString(1),
                identityPublicKey = cursor.getBlob(2),
                identityPrivateSeed = cursor.getBlob(3),
                deviceKeyId = cursor.getString(4),
                devicePublicKey = cursor.getBlob(5),
                devicePrivateSeed = cursor.getBlob(6)
            )
        }
    }

    fun activeDeviceKey(serverOrigin: String, remoteUserId: String, identityRef: String): StoredDeviceKey? {
        return deviceKeyWithStatus(serverOrigin, remoteUserId, identityRef, "ACTIVE")
            ?: standaloneDeviceKeyWithStatus(serverOrigin, remoteUserId, identityRef, "ACTIVE")
    }

    fun pendingStandaloneDeviceKey(
        serverOrigin: String,
        remoteUserId: String,
        identityRef: String
    ): StoredDeviceKey? =
        standaloneDeviceKeyWithStatus(serverOrigin, remoteUserId, identityRef, "PENDING")

    fun savePendingStandaloneDeviceKey(
        serverOrigin: String,
        remoteUserId: String,
        identityRef: String,
        material: DeviceKeyMaterial
    ) {
        val values = ContentValues().apply {
            put("device_key_id", material.keyId)
            put("identity_ref", identityRef)
            put("server_origin", serverOrigin.trimEnd('/'))
            put("remote_user_id", remoteUserId)
            put("public_key", material.publicKey)
            put("private_seed", material.privateSeed)
            put("status", "PENDING")
            put("created_at", System.currentTimeMillis())
        }
        requireDatabase().insertWithOnConflict(
            "standalone_device_keys",
            null,
            values,
            SQLiteDatabase.CONFLICT_ABORT
        )
    }

    fun markStandaloneDeviceAuthorized(
        serverOrigin: String,
        remoteUserId: String,
        identityRef: String,
        deviceKeyId: String,
        deviceId: String
    ) {
        val updated = requireDatabase().update(
            "standalone_device_keys",
            ContentValues().apply {
                put("device_id", deviceId)
                put("status", "ACTIVE")
            },
            "device_key_id = ? AND identity_ref = ? AND server_origin = ? " +
                "AND remote_user_id = ? AND status = 'PENDING'",
            arrayOf(deviceKeyId, identityRef, serverOrigin.trimEnd('/'), remoteUserId)
        )
        require(updated == 1) { "No existe la clave de dispositivo pendiente." }
    }

    private fun deviceKeyWithStatus(
        serverOrigin: String,
        remoteUserId: String,
        identityRef: String,
        status: String
    ): StoredDeviceKey? {
        IdentityRef.validate(identityRef)
        return requireDatabase().rawQuery(
            """
            SELECT device_key_id, public_key, device_id, status, private_seed
            FROM local_device_keys
            WHERE identity_ref = ? AND server_origin = ? AND remote_user_id = ? AND status = ?
            ORDER BY created_at DESC
            LIMIT 1
            """.trimIndent(),
            arrayOf(identityRef, serverOrigin.trimEnd('/'), remoteUserId, status)
        ).use { cursor ->
            if (!cursor.moveToFirst()) null
            else StoredDeviceKey(
                identityRef = identityRef,
                keyId = cursor.getString(0),
                publicKey = cursor.getBlob(1),
                deviceId = cursor.getString(2),
                status = cursor.getString(3),
                privateSeed = cursor.getBlob(4)
            )
        }
    }

    private fun standaloneDeviceKeyWithStatus(
        serverOrigin: String,
        remoteUserId: String,
        identityRef: String,
        status: String
    ): StoredDeviceKey? = requireDatabase().rawQuery(
        """
        SELECT device_key_id, public_key, device_id, status, private_seed
        FROM standalone_device_keys
        WHERE identity_ref = ? AND server_origin = ? AND remote_user_id = ? AND status = ?
        ORDER BY created_at DESC
        LIMIT 1
        """.trimIndent(),
        arrayOf(identityRef, serverOrigin.trimEnd('/'), remoteUserId, status)
    ).use { cursor ->
        if (!cursor.moveToFirst()) null
        else StoredDeviceKey(
            identityRef = identityRef,
            keyId = cursor.getString(0),
            publicKey = cursor.getBlob(1),
            deviceId = cursor.getString(2),
            status = cursor.getString(3),
            privateSeed = cursor.getBlob(4)
        )
    }

    fun markIdentityBootstrapped(
        serverOrigin: String,
        remoteUserId: String,
        identityRef: String,
        deviceKeyId: String,
        deviceId: String
    ) {
        IdentityRef.validate(identityRef)
        require(deviceId.isNotBlank()) { "El identificador de dispositivo es requerido." }
        val database = requireDatabase()
        database.beginTransaction()
        try {
            val updated = database.update(
                "local_device_keys",
                ContentValues().apply {
                    put("device_id", deviceId)
                    put("status", "ACTIVE")
                },
                "device_key_id = ? AND identity_ref = ? AND server_origin = ? AND remote_user_id = ? " +
                    "AND status = 'PENDING'",
                arrayOf(deviceKeyId, identityRef, serverOrigin.trimEnd('/'), remoteUserId)
            )
            require(updated == 1) { "No existe la clave de dispositivo pendiente del bootstrap." }
            database.update(
                "accounts",
                ContentValues().apply { put("identity_ref", identityRef) },
                "server_origin = ? AND remote_user_id = ?",
                arrayOf(serverOrigin.trimEnd('/'), remoteUserId)
            )
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
    }

    fun saveRecoveryState(
        serverOrigin: String,
        remoteUserId: String,
        identityRef: String,
        status: String,
        keyId: String?,
        protocolVersion: Int?,
        configuredAt: Long?
    ) {
        IdentityRef.validate(identityRef)
        require(status in RECOVERY_STATES) { "El estado local de recuperación no es válido." }
        val origin = serverOrigin.trimEnd('/')
        ensureServer(origin)
        val values = ContentValues().apply {
            put("server_origin", origin)
            put("remote_user_id", remoteUserId)
            put("identity_ref", identityRef)
            put("status", status)
            put("key_id", keyId)
            if (protocolVersion == null) putNull("protocol_version")
            else put("protocol_version", protocolVersion)
            if (configuredAt == null) putNull("configured_at")
            else put("configured_at", configuredAt)
            put("updated_at", System.currentTimeMillis())
        }
        upsert(
            "identity_recovery_state",
            values,
            "server_origin = ? AND remote_user_id = ? AND identity_ref = ?",
            arrayOf(origin, remoteUserId, identityRef)
        )
    }

    fun recoveryState(serverOrigin: String, remoteUserId: String, identityRef: String): LocalRecoveryState? {
        IdentityRef.validate(identityRef)
        return requireDatabase().rawQuery(
            """
            SELECT status, key_id, protocol_version, configured_at, updated_at
            FROM identity_recovery_state
            WHERE server_origin = ? AND remote_user_id = ? AND identity_ref = ?
            """.trimIndent(),
            arrayOf(serverOrigin.trimEnd('/'), remoteUserId, identityRef)
        ).use { cursor ->
            if (!cursor.moveToFirst()) null
            else LocalRecoveryState(
                status = cursor.getString(0),
                keyId = cursor.getString(1),
                protocolVersion = if (cursor.isNull(2)) null else cursor.getInt(2),
                configuredAt = if (cursor.isNull(3)) null else cursor.getLong(3),
                updatedAt = cursor.getLong(4)
            )
        }
    }

    fun startDirectConversation(
        serverOrigin: String,
        remoteUserId: String,
        title: String,
        localAccountId: String = "",
        peerIdentityId: String? = null,
        peerDeviceId: String? = null,
        peerIdentityRef: String? = null,
        localIdentityRef: String? = null
    ): String {
        val normalizedOrigin = serverOrigin.trimEnd('/')
        require(normalizedOrigin.isNotBlank()) { "El servidor de la conversación es requerido." }
        require(remoteUserId.isNotBlank()) { "El usuario de la conversación es requerido." }
        require(title.isNotBlank()) { "El nombre del contacto es requerido." }

        ensureServer(normalizedOrigin)
        val existingCursor = requireDatabase().rawQuery(
            """
            SELECT conversation_id
            FROM conversations
            WHERE route_server_origin = ? AND peer_remote_user_id = ?
              AND local_account_id = ?
            LIMIT 1
            """.trimIndent(),
            arrayOf(normalizedOrigin, remoteUserId, localAccountId)
        )
        val existingId = existingCursor.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
        val canonicalId = if (!localIdentityRef.isNullOrBlank() && !peerIdentityRef.isNullOrBlank()) {
            IdentityRef.directConversationId(
                normalizedOrigin,
                localIdentityRef,
                peerIdentityRef
            )
        } else {
            null
        }
        val conversationId = existingId ?: canonicalId ?: UUID.nameUUIDFromBytes(
            if (localAccountId.isBlank()) {
                "$normalizedOrigin\n$remoteUserId"
            } else {
                "$normalizedOrigin\n$localAccountId\n$remoteUserId"
            }.toByteArray(Charsets.UTF_8)
        ).toString()
        saveConversation(
            conversationId = conversationId,
            routeServerOrigin = normalizedOrigin,
            kind = "DIRECT",
            title = title.trim(),
            remoteUserId = remoteUserId,
            localAccountId = localAccountId,
            peerIdentityId = peerIdentityId,
            peerDeviceId = peerDeviceId
        )
        if (!localIdentityRef.isNullOrBlank()) {
            saveConversationMember(conversationId, localIdentityRef, normalizedOrigin)
        }
        if (!peerIdentityRef.isNullOrBlank()) {
            saveConversationMember(conversationId, peerIdentityRef, normalizedOrigin)
        }
        return conversationId
    }

    fun migrateLegacyDirectConversations(
        serverOrigin: String,
        localAccountId: String,
        remoteUserId: String,
        localIdentityRef: String,
        peerIdentityRef: String
    ): List<ConversationMigrationIssue> {
        IdentityRef.validate(localIdentityRef)
        IdentityRef.validate(peerIdentityRef)
        require(localAccountId.isNotBlank() && remoteUserId.isNotBlank()) {
            "La cuenta local y el usuario remoto son requeridos para migrar."
        }
        val origin = serverOrigin.trimEnd('/')
        val canonicalId = IdentityRef.directConversationId(
            origin,
            localIdentityRef,
            peerIdentityRef
        )
        val database = requireDatabase()
        val candidateIds = database.rawQuery(
            """
            SELECT conversation_id
            FROM conversations
            WHERE route_server_origin = ? AND local_account_id = ?
              AND peer_remote_user_id = ? AND kind = 'DIRECT'
              AND conversation_id <> ?
            ORDER BY conversation_id
            """.trimIndent(),
            arrayOf(origin, localAccountId, remoteUserId, canonicalId)
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.getString(0))
            }
        }
        if (candidateIds.isEmpty()) return emptyList()

        val expectedMembers = setOf(localIdentityRef, peerIdentityRef)
        val issues = mutableListOf<ConversationMigrationIssue>()
        candidateIds.forEach { legacyId ->
            val members = database.rawQuery(
                """
                SELECT identity_ref FROM conversation_members
                WHERE conversation_id = ? AND server_origin = ?
                """.trimIndent(),
                arrayOf(legacyId, origin)
            ).use { cursor ->
                buildSet {
                    while (cursor.moveToNext()) add(cursor.getString(0))
                }
            }
            val knownContactMatches = members.isEmpty() && database.rawQuery(
                """
                SELECT 1 FROM contacts
                WHERE identity_ref = ? AND server_origin = ? AND remote_user_id = ?
                """.trimIndent(),
                arrayOf(peerIdentityRef, origin, remoteUserId)
            ).use { cursor -> cursor.moveToFirst() }
            if (members != expectedMembers && !knownContactMatches) {
                issues += ConversationMigrationIssue(
                    legacyId,
                    "No hay membresía o contacto verificado que demuestre ambas identidades."
                )
                return@forEach
            }

            try {
                migrateConversationId(database, legacyId, canonicalId)
            } catch (exception: Exception) {
                issues += ConversationMigrationIssue(
                    legacyId,
                    exception.message ?: "La migración entró en conflicto; se conservó la conversación."
                )
            }
        }
        return issues
    }

    private fun migrateConversationId(
        database: SQLiteDatabase,
        legacyId: String,
        canonicalId: String
    ) {
        database.beginTransaction()
        try {
            val source = conversationMigrationRecord(database, legacyId)
                ?: error("La conversación de origen ya no existe.")
            val target = conversationMigrationRecord(database, canonicalId)
            if (source.kind != "DIRECT" ||
                (target != null && (
                    target.kind != "DIRECT" ||
                        target.serverOrigin != source.serverOrigin ||
                        target.localAccountId != source.localAccountId ||
                        target.remoteUserId != source.remoteUserId
                    ))
            ) {
                error("La conversación canónica existente no coincide con la conversación de origen.")
            }

            if (target == null) {
                val columns = database.rawQuery(
                    "PRAGMA table_info(conversations)",
                    null
                ).use { cursor ->
                    buildList {
                        while (cursor.moveToNext()) add(cursor.getString(1))
                    }
                }
                val copyColumns = columns.filterNot { it == "conversation_id" }
                val columnSql = (listOf("conversation_id") + copyColumns)
                    .joinToString(", ") { "\"$it\"" }
                val selectSql = (listOf("?") + copyColumns.map { "\"$it\"" })
                    .joinToString(", ")
                database.execSQL(
                    "INSERT INTO conversations ($columnSql) SELECT $selectSql " +
                        "FROM conversations WHERE conversation_id = ?",
                    arrayOf(canonicalId, legacyId)
                )
            }

            mergeConversationMembers(database, legacyId, canonicalId)
            mergeMessageSequences(database, legacyId, canonicalId)
            database.execSQL(
                "UPDATE messages SET conversation_id = ? WHERE conversation_id = ?",
                arrayOf(canonicalId, legacyId)
            )
            database.execSQL(
                "UPDATE file_transfers SET conversation_id = ? WHERE conversation_id = ?",
                arrayOf(canonicalId, legacyId)
            )
            check(database.delete(
                "conversations",
                "conversation_id = ?",
                arrayOf(legacyId)
            ) == 1) { "No se pudo retirar el identificador local anterior." }
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
    }

    private fun conversationMigrationRecord(
        database: SQLiteDatabase,
        conversationId: String
    ): ConversationMigrationRecord? = database.rawQuery(
        """
        SELECT kind, route_server_origin, local_account_id, peer_remote_user_id
        FROM conversations WHERE conversation_id = ?
        """.trimIndent(),
        arrayOf(conversationId)
    ).use { cursor ->
        if (!cursor.moveToFirst()) null else ConversationMigrationRecord(
            kind = cursor.getString(0),
            serverOrigin = cursor.getString(1),
            localAccountId = cursor.getString(2),
            remoteUserId = cursor.getString(3)
        )
    }

    private fun mergeConversationMembers(
        database: SQLiteDatabase,
        sourceId: String,
        targetId: String
    ) {
        database.execSQL(
            """
            INSERT OR IGNORE INTO conversation_members(conversation_id, identity_ref, server_origin)
            SELECT ?, identity_ref, server_origin
            FROM conversation_members WHERE conversation_id = ?
            """.trimIndent(),
            arrayOf(targetId, sourceId)
        )
        database.delete("conversation_members", "conversation_id = ?", arrayOf(sourceId))
    }

    private fun mergeMessageSequences(
        database: SQLiteDatabase,
        sourceId: String,
        targetId: String
    ) {
        val rows = database.rawQuery(
            """
            SELECT sender_device_id, next_sequence
            FROM message_sequences WHERE conversation_id = ?
            """.trimIndent(),
            arrayOf(sourceId)
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.getString(0) to cursor.getLong(1))
            }
        }
        rows.forEach { (deviceId, sourceSequence) ->
            val targetSequence = database.rawQuery(
                """
                SELECT next_sequence FROM message_sequences
                WHERE conversation_id = ? AND sender_device_id = ?
                """.trimIndent(),
                arrayOf(targetId, deviceId)
            ).use { cursor ->
                if (cursor.moveToFirst()) cursor.getLong(0) else null
            }
            if (targetSequence == null) {
                database.execSQL(
                    """
                    INSERT INTO message_sequences(conversation_id, sender_device_id, next_sequence)
                    VALUES (?, ?, ?)
                    """.trimIndent(),
                    arrayOf(targetId, deviceId, sourceSequence)
                )
            } else if (sourceSequence > targetSequence) {
                database.execSQL(
                    """
                    UPDATE message_sequences SET next_sequence = ?
                    WHERE conversation_id = ? AND sender_device_id = ?
                    """.trimIndent(),
                    arrayOf(sourceSequence, targetId, deviceId)
                )
            }
        }
        database.delete("message_sequences", "conversation_id = ?", arrayOf(sourceId))
    }

    fun profilePhotoPath(serverOrigin: String, remoteUserId: String): String? =
        requireDatabase().rawQuery(
            """
            SELECT image_path
            FROM local_profile_photos
            WHERE server_origin = ? AND remote_user_id = ?
            """.trimIndent(),
            arrayOf(serverOrigin.trimEnd('/'), remoteUserId)
        ).use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }

    fun saveProfilePhotoPath(serverOrigin: String, remoteUserId: String, imagePath: String) {
        require(imagePath.startsWith("profile/") && !imagePath.contains("..")) {
            "La ruta de la foto de perfil no es válida."
        }
        val normalizedOrigin = serverOrigin.trimEnd('/')
        ensureServer(normalizedOrigin)
        upsert(
            "local_profile_photos",
            ContentValues().apply {
                put("server_origin", normalizedOrigin)
                put("remote_user_id", remoteUserId)
                put("image_path", imagePath)
            },
            "server_origin = ? AND remote_user_id = ?",
            arrayOf(normalizedOrigin, remoteUserId)
        )
    }

    fun clearProfilePhotoPath(serverOrigin: String, remoteUserId: String) {
        requireDatabase().delete(
            "local_profile_photos",
            "server_origin = ? AND remote_user_id = ?",
            arrayOf(serverOrigin.trimEnd('/'), remoteUserId)
        )
    }

    fun profilePhotoPreferences(
        serverOrigin: String,
        remoteUserId: String
    ): Pair<String?, String?>? = requireDatabase().rawQuery(
        """
        SELECT selected_source, google_avatar_url
        FROM local_profile_photo_preferences
        WHERE server_origin = ? AND remote_user_id = ?
        """.trimIndent(),
        arrayOf(serverOrigin.trimEnd('/'), remoteUserId)
    ).use { cursor ->
        if (cursor.moveToFirst()) {
            (if (cursor.isNull(0)) null else cursor.getString(0)) to
                (if (cursor.isNull(1)) null else cursor.getString(1))
        } else {
            null
        }
    }

    fun saveProfilePhotoPreferences(
        serverOrigin: String,
        remoteUserId: String,
        selectedSource: String,
        googleAvatarUrl: String?
    ) {
        require(selectedSource in setOf("GOOGLE", "CUSTOM")) {
            "La fuente de la foto de perfil no es válida."
        }
        val normalizedOrigin = serverOrigin.trimEnd('/')
        ensureServer(normalizedOrigin)
        upsert(
            "local_profile_photo_preferences",
            ContentValues().apply {
                put("server_origin", normalizedOrigin)
                put("remote_user_id", remoteUserId)
                put("selected_source", selectedSource)
                if (googleAvatarUrl == null) putNull("google_avatar_url")
                else put("google_avatar_url", googleAvatarUrl)
            },
            "server_origin = ? AND remote_user_id = ?",
            arrayOf(normalizedOrigin, remoteUserId)
        )
    }

    fun claimLegacyConversations(serverOrigin: String, localAccountId: String) {
        require(localAccountId.isNotBlank()) { "La cuenta local es requerida." }
        requireDatabase().execSQL(
            """
            UPDATE conversations
            SET local_account_id = ?
            WHERE route_server_origin = ? AND local_account_id = ''
            """.trimIndent(),
            arrayOf(localAccountId, serverOrigin.trimEnd('/'))
        )
    }

    fun reassignConversations(serverOrigin: String, fromAccountId: String, toAccountId: String) {
        require(fromAccountId.isNotBlank() && toAccountId.isNotBlank()) {
            "Las cuentas locales son requeridas."
        }
        requireDatabase().execSQL(
            """
            UPDATE conversations
            SET local_account_id = ?
            WHERE route_server_origin = ? AND local_account_id = ?
            """.trimIndent(),
            arrayOf(toAccountId, serverOrigin.trimEnd('/'), fromAccountId)
        )
    }

    fun migrateServerOrigin(
        fromServerOrigin: String,
        toServerOrigin: String,
        accountIdMigrations: Map<String, String>
    ) {
        val from = fromServerOrigin.trimEnd('/')
        val to = toServerOrigin.trimEnd('/')
        if (from.isBlank() || to.isBlank() || from == to) return

        val database = requireDatabase()
        database.beginTransaction()
        try {
            ensureServer(to)

            val tableNames = database.rawQuery(
                "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%'",
                null
            ).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) add(cursor.getString(0))
                }
            }

            for (tableName in tableNames) {
                if (tableName == "servers") continue
                val columnNames = database.rawQuery(
                    "PRAGMA table_info(\"$tableName\")",
                    null
                ).use { cursor ->
                    buildList {
                        while (cursor.moveToNext()) add(cursor.getString(1))
                    }
                }

                for (columnName in setOf("server_origin", "route_server_origin")) {
                    if (columnName in columnNames) {
                        database.execSQL(
                            "UPDATE \"$tableName\" SET \"$columnName\" = ? WHERE \"$columnName\" = ?",
                            arrayOf(to, from)
                        )
                    }
                }

                if ("local_account_id" in columnNames) {
                    for ((fromAccountId, toAccountId) in accountIdMigrations) {
                        database.execSQL(
                            "UPDATE \"$tableName\" SET local_account_id = ? " +
                                "WHERE local_account_id = ?",
                            arrayOf(toAccountId, fromAccountId)
                        )
                    }
                }
            }
            database.execSQL("DELETE FROM servers WHERE server_origin = ?", arrayOf(from))
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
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

    fun saveContactProfile(
        localAccountId: String,
        serverOrigin: String,
        remoteUserId: String,
        username: String,
        email: String
    ) {
        require(localAccountId.isNotBlank()) { "La cuenta local del contacto es requerida." }
        require(remoteUserId.isNotBlank()) { "El usuario remoto del contacto es requerido." }
        val normalizedOrigin = serverOrigin.trimEnd('/')
        val values = ContentValues().apply {
            put("local_account_id", localAccountId)
            put("server_origin", normalizedOrigin)
            put("remote_user_id", remoteUserId)
            put("username", username.trim())
            put("email", email.trim())
        }
        upsert(
            "contact_profiles",
            values,
            "local_account_id = ? AND server_origin = ? AND remote_user_id = ?",
            arrayOf(localAccountId, normalizedOrigin, remoteUserId)
        )
    }

    fun saveLocalContactName(
        localAccountId: String,
        serverOrigin: String,
        remoteUserId: String,
        localName: String?
    ) {
        require(localAccountId.isNotBlank()) { "La cuenta local del contacto es requerida." }
        require(remoteUserId.isNotBlank()) { "El usuario remoto del contacto es requerido." }
        val normalizedOrigin = serverOrigin.trimEnd('/')
        val values = ContentValues().apply {
            put("local_account_id", localAccountId)
            put("server_origin", normalizedOrigin)
            put("remote_user_id", remoteUserId)
            put("local_name", localName?.trim()?.takeIf(String::isNotBlank))
        }
        upsert(
            "contact_profiles",
            values,
            "local_account_id = ? AND server_origin = ? AND remote_user_id = ?",
            arrayOf(localAccountId, normalizedOrigin, remoteUserId)
        )
    }

    fun updateContactUsername(
        localAccountId: String,
        serverOrigin: String,
        remoteUserId: String,
        contactIdentityRef: String,
        username: String,
        updatedAt: Long
    ): Boolean {
        require(localAccountId.isNotBlank()) { "La cuenta local del contacto es requerida." }
        require(remoteUserId.isNotBlank()) { "El usuario remoto del contacto es requerido." }
        require(updatedAt > 0) { "La versión del nombre público no es válida." }
        val normalizedOrigin = serverOrigin.trimEnd('/')
        val database = requireDatabase()
        database.beginTransaction()
        try {
            val isDirectContact = database.rawQuery(
                """
                SELECT 1
                FROM conversations conversation
                JOIN contacts contact
                  ON contact.server_origin = conversation.route_server_origin
                 AND contact.remote_user_id = conversation.peer_remote_user_id
                WHERE conversation.local_account_id = ?
                  AND conversation.kind = 'DIRECT'
                  AND contact.server_origin = ?
                  AND contact.remote_user_id = ?
                  AND contact.identity_ref = ?
                LIMIT 1
                """.trimIndent(),
                arrayOf(localAccountId, normalizedOrigin, remoteUserId, contactIdentityRef)
            ).use { it.moveToFirst() }
            if (!isDirectContact) return false

            val currentUpdatedAt = database.rawQuery(
                """
                SELECT username_updated_at FROM contact_profiles
                WHERE local_account_id = ? AND server_origin = ? AND remote_user_id = ?
                LIMIT 1
                """.trimIndent(),
                arrayOf(localAccountId, normalizedOrigin, remoteUserId)
            ).use { cursor ->
                if (cursor.moveToFirst()) cursor.getLong(0) else 0L
            }
            if (updatedAt < currentUpdatedAt) return false

            val profileValues = ContentValues().apply {
                put("local_account_id", localAccountId)
                put("server_origin", normalizedOrigin)
                put("remote_user_id", remoteUserId)
                put("username", username)
                put("username_updated_at", updatedAt)
            }
            if (
                database.update(
                    "contact_profiles",
                    profileValues,
                    "local_account_id = ? AND server_origin = ? AND remote_user_id = ?",
                    arrayOf(localAccountId, normalizedOrigin, remoteUserId)
                ) == 0
            ) {
                database.insertOrThrow("contact_profiles", null, profileValues)
            }

            val displayName = "~ $username"
            val contactValues = ContentValues().apply { put("display_name", displayName) }
            database.update(
                "contacts",
                contactValues,
                "server_origin = ? AND remote_user_id = ? AND identity_ref = ?",
                arrayOf(normalizedOrigin, remoteUserId, contactIdentityRef)
            )
            database.update(
                "profile_avatar_contacts",
                contactValues,
                "server_origin = ? AND remote_user_id = ? AND contact_identity_ref = ?",
                arrayOf(normalizedOrigin, remoteUserId, contactIdentityRef)
            )
            database.setTransactionSuccessful()
            return true
        } finally {
            database.endTransaction()
        }
    }

    fun authorizeCallPeer(
        serverOrigin: String,
        localAccountId: String,
        ownerIdentityId: String,
        peerIdentityId: String
    ) {
        validateCallRuleScope(localAccountId, ownerIdentityId, peerIdentityId)
        val normalizedServer = serverOrigin.trimEnd('/')
        val database = requireDatabase()
        database.beginTransaction()
        try {
            check(
                readCallAccessRule(
                    database,
                    normalizedServer,
                    localAccountId,
                    ownerIdentityId,
                    peerIdentityId
                )?.blocked != true
            ) { "Desbloquea la identidad antes de autorizarla para llamar." }
            writeCallAccessRule(
                database,
                normalizedServer,
                localAccountId,
                ownerIdentityId,
                peerIdentityId,
                allowed = true,
                blocked = false
            )
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
    }

    fun blockCallPeer(
        serverOrigin: String,
        localAccountId: String,
        ownerIdentityId: String,
        peerIdentityId: String
    ) {
        validateCallRuleScope(localAccountId, ownerIdentityId, peerIdentityId)
        val normalizedServer = serverOrigin.trimEnd('/')
        val database = requireDatabase()
        database.beginTransaction()
        try {
            writeCallAccessRule(
                database,
                normalizedServer,
                localAccountId,
                ownerIdentityId,
                peerIdentityId,
                allowed = false,
                blocked = true
            )
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
    }

    fun unblockCallPeer(
        serverOrigin: String,
        localAccountId: String,
        ownerIdentityId: String,
        peerIdentityId: String
    ) {
        validateCallRuleScope(localAccountId, ownerIdentityId, peerIdentityId)
        val normalizedServer = serverOrigin.trimEnd('/')
        val database = requireDatabase()
        database.beginTransaction()
        try {
            database.update(
                "call_access_rules",
                ContentValues().apply {
                    put("allowed", 0)
                    put("blocked", 0)
                    put("updated_at", System.currentTimeMillis())
                },
                CALL_ACCESS_RULE_WHERE,
                arrayOf(normalizedServer, localAccountId, ownerIdentityId, peerIdentityId)
            )
            database.delete(
                "call_access_rules",
                "$CALL_ACCESS_RULE_WHERE AND allowed = 0 AND blocked = 0",
                arrayOf(normalizedServer, localAccountId, ownerIdentityId, peerIdentityId)
            )
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
    }

    fun revokeCallPermission(
        serverOrigin: String,
        localAccountId: String,
        ownerIdentityId: String,
        peerIdentityId: String
    ) {
        validateCallRuleScope(localAccountId, ownerIdentityId, peerIdentityId)
        val normalizedServer = serverOrigin.trimEnd('/')
        val database = requireDatabase()
        database.beginTransaction()
        try {
            val rule = readCallAccessRule(
                database,
                normalizedServer,
                localAccountId,
                ownerIdentityId,
                peerIdentityId
            )
            if (rule?.blocked == true) {
                database.update(
                    "call_access_rules",
                    ContentValues().apply {
                        put("allowed", 0)
                        put("updated_at", System.currentTimeMillis())
                    },
                    CALL_ACCESS_RULE_WHERE,
                    arrayOf(normalizedServer, localAccountId, ownerIdentityId, peerIdentityId)
                )
            } else {
                database.delete(
                    "call_access_rules",
                    CALL_ACCESS_RULE_WHERE,
                    arrayOf(normalizedServer, localAccountId, ownerIdentityId, peerIdentityId)
                )
            }
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
    }

    fun callAccessRule(
        serverOrigin: String,
        localAccountId: String,
        ownerIdentityId: String,
        peerIdentityId: String
    ): CallAccessRule? {
        validateCallRuleScope(localAccountId, ownerIdentityId, peerIdentityId)
        return readCallAccessRule(
            requireDatabase(),
            serverOrigin.trimEnd('/'),
            localAccountId,
            ownerIdentityId,
            peerIdentityId
        )
    }

    fun callAccessRules(
        serverOrigin: String,
        localAccountId: String,
        ownerIdentityId: String
    ): List<CallAccessRule> {
        require(localAccountId.isNotBlank() && ownerIdentityId.isNotBlank()) {
            "La cuenta local y la identidad propietaria son requeridas."
        }
        val normalizedServer = serverOrigin.trimEnd('/')
        return requireDatabase().rawQuery(
            """
            SELECT peer_identity_id, allowed, blocked, updated_at
            FROM call_access_rules
            WHERE server_origin = ? AND local_account_id = ? AND owner_identity_id = ?
            ORDER BY updated_at DESC, peer_identity_id
            """.trimIndent(),
            arrayOf(normalizedServer, localAccountId, ownerIdentityId)
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(
                        CallAccessRule(
                            serverOrigin = normalizedServer,
                            localAccountId = localAccountId,
                            ownerIdentityId = ownerIdentityId,
                            peerIdentityId = cursor.getString(0),
                            allowed = cursor.getInt(1) != 0,
                            blocked = cursor.getInt(2) != 0,
                            updatedAt = cursor.getLong(3)
                        )
                    )
                }
            }
        }
    }

    private fun writeCallAccessRule(
        database: SQLiteDatabase,
        serverOrigin: String,
        localAccountId: String,
        ownerIdentityId: String,
        peerIdentityId: String,
        allowed: Boolean,
        blocked: Boolean
    ) {
        val values = ContentValues().apply {
            put("server_origin", serverOrigin)
            put("local_account_id", localAccountId)
            put("owner_identity_id", ownerIdentityId)
            put("peer_identity_id", peerIdentityId)
            put("allowed", if (allowed) 1 else 0)
            put("blocked", if (blocked) 1 else 0)
            put("updated_at", System.currentTimeMillis())
        }
        database.insertWithOnConflict(
            "call_access_rules",
            null,
            values,
            SQLiteDatabase.CONFLICT_REPLACE
        )
    }

    private fun readCallAccessRule(
        database: SQLiteDatabase,
        serverOrigin: String,
        localAccountId: String,
        ownerIdentityId: String,
        peerIdentityId: String
    ): CallAccessRule? = database.rawQuery(
        """
        SELECT allowed, blocked, updated_at
        FROM call_access_rules
        WHERE server_origin = ? AND local_account_id = ?
          AND owner_identity_id = ? AND peer_identity_id = ?
        """.trimIndent(),
        arrayOf(serverOrigin, localAccountId, ownerIdentityId, peerIdentityId)
    ).use { cursor ->
        if (!cursor.moveToFirst()) {
            null
        } else {
            CallAccessRule(
                serverOrigin = serverOrigin,
                localAccountId = localAccountId,
                ownerIdentityId = ownerIdentityId,
                peerIdentityId = peerIdentityId,
                allowed = cursor.getInt(0) != 0,
                blocked = cursor.getInt(1) != 0,
                updatedAt = cursor.getLong(2)
            )
        }
    }

    private fun validateCallRuleScope(
        localAccountId: String,
        ownerIdentityId: String,
        peerIdentityId: String
    ) {
        require(localAccountId.isNotBlank()) { "La cuenta local es requerida." }
        require(ownerIdentityId.isNotBlank() && peerIdentityId.isNotBlank()) {
            "Las identidades de la regla son requeridas."
        }
        require(ownerIdentityId != peerIdentityId) {
            "Una identidad no puede autorizarse o bloquearse a sí misma."
        }
    }

    fun saveProfileAvatarContact(
        ownerIdentityRef: String,
        contactIdentityRef: String,
        serverOrigin: String,
        remoteUserId: String,
        displayName: String
    ) {
        val database = requireDatabase()
        val values = ContentValues().apply {
            put("owner_identity_ref", ownerIdentityRef)
            put("contact_identity_ref", contactIdentityRef)
            put("server_origin", serverOrigin.trimEnd('/'))
            put("remote_user_id", remoteUserId)
            put("display_name", displayName)
        }
        database.insertWithOnConflict(
            "profile_avatar_contacts",
            null,
            values,
            SQLiteDatabase.CONFLICT_IGNORE
        )
        database.update(
            "profile_avatar_contacts",
            ContentValues().apply {
                put("remote_user_id", remoteUserId)
                put("display_name", displayName)
            },
            "owner_identity_ref = ? AND contact_identity_ref = ? AND server_origin = ?",
            arrayOf(ownerIdentityRef, contactIdentityRef, serverOrigin.trimEnd('/'))
        )
    }

    fun syncProfileAvatarContactsFromChats(
        ownerIdentityRef: String,
        localAccountId: String
    ) {
        val knownContacts = requireDatabase().rawQuery(
            """
            SELECT DISTINCT contact.identity_ref, contact.server_origin,
                   contact.remote_user_id,
                   COALESCE(
                       NULLIF(profile.local_name, ''),
                       CASE WHEN profile.username <> ''
                           THEN '~ ' || profile.username END,
                       NULLIF(contact.email, ''),
                       'Contacto'
                   )
            FROM conversations conversation
            INNER JOIN contacts contact
                ON RTRIM(contact.server_origin, '/') = RTRIM(conversation.route_server_origin, '/')
                AND contact.remote_user_id = conversation.peer_remote_user_id
            LEFT JOIN contact_profiles profile
                ON profile.local_account_id = conversation.local_account_id
                AND profile.server_origin = conversation.route_server_origin
                AND profile.remote_user_id = conversation.peer_remote_user_id
            WHERE conversation.local_account_id = ?
                AND conversation.kind = 'DIRECT'
            ORDER BY contact.display_name COLLATE NOCASE
            """.trimIndent(),
            arrayOf(localAccountId)
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(
                        ProfileAvatarContact(
                            identityRef = cursor.getString(0),
                            serverOrigin = cursor.getString(1),
                            remoteUserId = cursor.getString(2),
                            displayName = cursor.getString(3),
                            allowed = false
                        )
                    )
                }
            }
        }
        knownContacts.forEach { contact ->
            saveProfileAvatarContact(
                ownerIdentityRef = ownerIdentityRef,
                contactIdentityRef = contact.identityRef,
                serverOrigin = contact.serverOrigin,
                remoteUserId = contact.remoteUserId,
                displayName = contact.displayName
            )
        }
    }

    fun profileAvatarContacts(ownerIdentityRef: String): List<ProfileAvatarContact> =
        requireDatabase().rawQuery(
            """
            SELECT contact_identity_ref, server_origin, remote_user_id, display_name, allowed
            FROM profile_avatar_contacts
            WHERE owner_identity_ref = ?
            ORDER BY display_name COLLATE NOCASE
            """.trimIndent(),
            arrayOf(ownerIdentityRef)
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(
                        ProfileAvatarContact(
                            identityRef = cursor.getString(0),
                            serverOrigin = cursor.getString(1),
                            remoteUserId = cursor.getString(2),
                            displayName = cursor.getString(3),
                            allowed = cursor.getInt(4) != 0
                        )
                    )
                }
            }
        }

    fun profileAvatarContactDiscoveryDiagnostics(
        ownerIdentityRef: String,
        localAccountId: String
    ): List<ProfileAvatarContactDiscoveryDiagnostic> =
        requireDatabase().rawQuery(
            """
            SELECT conversation.conversation_id, conversation.title,
                   conversation.route_server_origin, conversation.peer_remote_user_id,
                   conversation.peer_identity_id, contact.display_name, contact.identity_ref,
                   profile.contact_identity_ref, profile.allowed
            FROM conversations conversation
            LEFT JOIN contacts contact
                ON RTRIM(contact.server_origin, '/') =
                   RTRIM(conversation.route_server_origin, '/')
                AND contact.remote_user_id = conversation.peer_remote_user_id
            LEFT JOIN profile_avatar_contacts profile
                ON profile.owner_identity_ref = ?
                AND profile.contact_identity_ref = contact.identity_ref
                AND RTRIM(profile.server_origin, '/') =
                    RTRIM(conversation.route_server_origin, '/')
            WHERE conversation.local_account_id = ?
                AND conversation.kind = 'DIRECT'
            ORDER BY conversation.title COLLATE NOCASE, conversation.conversation_id
            """.trimIndent(),
            arrayOf(ownerIdentityRef, localAccountId)
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val profileContactExists = !cursor.isNull(7)
                    add(
                        ProfileAvatarContactDiscoveryDiagnostic(
                            conversationId = cursor.getString(0),
                            conversationTitle = cursor.getString(1),
                            serverOrigin = cursor.getString(2),
                            remoteUserId = if (cursor.isNull(3)) null else cursor.getString(3),
                            peerIdentityId = if (cursor.isNull(4)) null else cursor.getString(4),
                            contactDisplayName = if (cursor.isNull(5)) null else cursor.getString(5),
                            contactIdentityRef = if (cursor.isNull(6)) null else cursor.getString(6),
                            profileContactExists = profileContactExists,
                            allowed = if (profileContactExists) cursor.getInt(8) != 0 else null
                        )
                    )
                }
            }
        }

    fun setProfileAvatarContactAllowed(
        ownerIdentityRef: String,
        contactIdentityRef: String,
        allowed: Boolean
    ) {
        val updated = requireDatabase().update(
            "profile_avatar_contacts",
            ContentValues().apply { put("allowed", if (allowed) 1 else 0) },
            "owner_identity_ref = ? AND contact_identity_ref = ?",
            arrayOf(ownerIdentityRef, contactIdentityRef)
        )
        check(updated > 0) { "El contacto de perfil ya no existe." }
    }

    fun profileAvatarAllowedRecipients(ownerIdentityRef: String): List<String> =
        requireDatabase().rawQuery(
            """
            SELECT contact_identity_ref
            FROM profile_avatar_contacts
            WHERE owner_identity_ref = ? AND allowed = 1
            ORDER BY contact_identity_ref
            """.trimIndent(),
            arrayOf(ownerIdentityRef)
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.getString(0))
            }
        }

    fun applyProfileAvatarPolicyRecipients(
        ownerIdentityRef: String,
        recipients: List<String>
    ) {
        val allowed = recipients.toSet()
        profileAvatarContacts(ownerIdentityRef).forEach { contact ->
            if (contact.allowed != (contact.identityRef in allowed)) {
                setProfileAvatarContactAllowed(
                    ownerIdentityRef,
                    contact.identityRef,
                    contact.identityRef in allowed
                )
            }
        }
    }

    fun setProfileAvatarSharingEnabled(
        localAccountId: String,
        ownerIdentityRef: String,
        enabled: Boolean
    ) {
        val values = ContentValues().apply {
            put("local_account_id", localAccountId)
            put("owner_identity_ref", ownerIdentityRef)
            put("enabled", if (enabled) 1 else 0)
            put("privacy_mode", "TLS_ONLY")
        }
        upsert(
            "profile_avatar_sharing_settings",
            values,
            "local_account_id = ? AND owner_identity_ref = ?",
            arrayOf(localAccountId, ownerIdentityRef)
        )
    }

    fun profileAvatarSharingEnabled(localAccountId: String, ownerIdentityRef: String): Boolean =
        requireDatabase().rawQuery(
            """
            SELECT enabled FROM profile_avatar_sharing_settings
            WHERE local_account_id = ? AND owner_identity_ref = ? AND privacy_mode = 'TLS_ONLY'
            """.trimIndent(),
            arrayOf(localAccountId, ownerIdentityRef)
        ).use { cursor -> cursor.moveToFirst() && cursor.getInt(0) != 0 }

    fun saveProfileAvatarMetadata(metadata: StoredProfileAvatarMetadata) {
        require(metadata.stateType == "POLICY" || metadata.stateType == "MANIFEST") {
            "Tipo de metadatos de perfil no válido."
        }
        val values = ContentValues().apply {
            put("identity_ref", metadata.identityRef)
            put("state_type", metadata.stateType)
            put("version", metadata.version)
            put("state_hash", metadata.stateHash)
            put("payload_json", metadata.payloadJson)
            put("signature", metadata.signature)
            put("updated_at", System.currentTimeMillis())
        }
        upsert(
            "profile_avatar_metadata",
            values,
            "identity_ref = ? AND state_type = ?",
            arrayOf(metadata.identityRef, metadata.stateType)
        )
    }

    fun profileAvatarMetadata(identityRef: String, stateType: String): StoredProfileAvatarMetadata? =
        requireDatabase().rawQuery(
            """
            SELECT version, state_hash, payload_json, signature
            FROM profile_avatar_metadata
            WHERE identity_ref = ? AND state_type = ?
            """.trimIndent(),
            arrayOf(identityRef, stateType)
        ).use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            StoredProfileAvatarMetadata(
                identityRef,
                stateType,
                cursor.getLong(0),
                cursor.getString(1),
                cursor.getString(2),
                cursor.getString(3)
            )
        }

    fun accountIdentityRef(serverOrigin: String, remoteUserId: String): String? =
        requireDatabase().rawQuery(
            """
            SELECT identity_ref FROM accounts
            WHERE server_origin = ? AND remote_user_id = ?
            """.trimIndent(),
            arrayOf(serverOrigin.trimEnd('/'), remoteUserId)
        ).use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0)?.takeIf(String::isNotBlank) else null
        }

    fun setAccountIdentityRef(
        serverOrigin: String,
        remoteUserId: String,
        identityRef: String
    ) {
        IdentityRef.validate(identityRef)
        require(remoteUserId.isNotBlank()) { "La cuenta local del servidor es requerida." }
        val normalizedOrigin = serverOrigin.trimEnd('/')
        ensureServer(normalizedOrigin)
        val database = requireDatabase()
        database.insertWithOnConflict(
            "accounts",
            null,
            ContentValues().apply {
                put("server_origin", normalizedOrigin)
                put("remote_user_id", remoteUserId)
                put("verified_email", "")
                put("identity_ref", identityRef)
            },
            SQLiteDatabase.CONFLICT_IGNORE
        )
        val updated = database.update(
            "accounts",
            ContentValues().apply { put("identity_ref", identityRef) },
            "server_origin = ? AND remote_user_id = ?",
            arrayOf(normalizedOrigin, remoteUserId)
        )
        check(updated == 1) { "No se pudo asociar la identidad con la cuenta local." }
    }

    fun saveConversation(
        conversationId: String,
        routeServerOrigin: String,
        kind: String,
        title: String,
        lastActivityAt: Long = 0,
        remoteUserId: String? = null,
        peerIdentityId: String? = null,
        peerDeviceId: String? = null,
        persistenceMode: MessagePersistenceMode? = null,
        localAccountId: String = ""
    ) {
        require(kind == "DIRECT" || kind == "GROUP") { "Tipo de conversación no válido." }
        val values = ContentValues().apply {
            put("conversation_id", conversationId)
            put("route_server_origin", routeServerOrigin)
            put("kind", kind)
            put("title", title)
            remoteUserId?.let { put("peer_remote_user_id", it) }
            peerIdentityId?.let { put("peer_identity_id", it) }
            peerDeviceId?.let { put("peer_device_id", it) }
            persistenceMode?.let { put("persistence_mode", it.databaseValue) }
            put("local_account_id", localAccountId)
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
        operationId: String = messageId,
        conversationId: String,
        senderIdentityRef: String,
        senderDeviceId: String? = null,
        createdAt: Long,
        plaintext: String,
        encryptedEnvelope: ByteArray,
        deliveryState: String,
        isMine: Boolean,
        encryptionMode: MessageEncryptionMode = MessageEncryptionMode.PLAINTEXT,
        deliveryDiagnostic: String? = null,
        clientCreatedAt: Long = createdAt,
        senderSequence: Long? = null,
        acceptedAt: Long? = null,
        deliveredAt: Long? = null,
        serverSequence: Long? = null,
        pendingEnvelope: ByteArray = encryptedEnvelope,
        stickerAttachment: StoredMessageSticker? = null,
        gifAttachment: StoredMessageGif? = null
    ): Boolean {
        require(encryptedEnvelope.isNotEmpty()) { "El mensaje debe tener un sobre E2EE." }
        require(pendingEnvelope.isNotEmpty()) { "El paquete pendiente no puede estar vacío." }
        require(deliveryState in DELIVERY_STATES) { "Estado de entrega no válido." }
        val database = requireDatabase()
        database.beginTransaction()
        try {
            val alreadyDeletedForEveryone = database.rawQuery(
                "SELECT 1 FROM remote_message_deletions WHERE message_id = ?",
                arrayOf(messageId)
            ).use { cursor -> cursor.moveToFirst() }
            val messageValues = ContentValues().apply {
                put("message_id", messageId)
                put("operation_id", operationId)
                put("conversation_id", conversationId)
                put("sender_identity_ref", senderIdentityRef)
                senderDeviceId?.let { put("sender_device_id", it) }
                put("created_at", createdAt)
                put("client_created_at", clientCreatedAt)
                senderSequence?.let { put("sender_sequence", it) }
                acceptedAt?.let { put("accepted_at", it) }
                deliveredAt?.let { put("delivered_at", it) }
                serverSequence?.let { put("server_sequence", it) }
                put(
                    "plaintext",
                    if (alreadyDeletedForEveryone) {
                        DELETED_MESSAGE_PLACEHOLDER
                    } else {
                        plaintext
                    }
                )
                put(
                    "encrypted_envelope",
                    if (alreadyDeletedForEveryone) byteArrayOf() else encryptedEnvelope
                )
                put("delivery_state", deliveryState)
                put("sender_is_local", if (isMine) 1 else 0)
                put("encryption_mode", encryptionMode.databaseValue)
                put("deleted_for_everyone", if (alreadyDeletedForEveryone) 1 else 0)
                deliveryDiagnostic?.let { put("delivery_diagnostic", it) }
            }
            val existing = database.rawQuery(
                "SELECT 1 FROM messages WHERE message_id = ? OR operation_id = ?",
                arrayOf(messageId, operationId)
            ).use { cursor -> cursor.moveToFirst() }
            if (existing) {
                database.setTransactionSuccessful()
                return false
            }
            database.insertOrThrow("messages", null, messageValues)

            val routeCursor = database.rawQuery(
                "SELECT route_server_origin, local_account_id FROM conversations WHERE conversation_id = ?",
                arrayOf(conversationId)
            )
            val conversationScope = routeCursor.use { cursor ->
                check(cursor.moveToFirst()) { "La conversación local no existe." }
                cursor.getString(0) to cursor.getString(1)
            }
            val routeServerOrigin = conversationScope.first
            if (!alreadyDeletedForEveryone) stickerAttachment?.let { attachment ->
                require(attachment.messageId == messageId) {
                    "La referencia del sticker no coincide con el mensaje."
                }
                require(attachment.serverOrigin.trimEnd('/') == routeServerOrigin.trimEnd('/')) {
                    "El sticker pertenece a otro servidor."
                }
                require(attachment.localAccountId == conversationScope.second) {
                    "El sticker pertenece a otra cuenta."
                }
                insertMessageSticker(database, attachment)
            }
            if (!alreadyDeletedForEveryone) gifAttachment?.let { attachment ->
                require(attachment.messageId == messageId) {
                    "La referencia del GIF no coincide con el mensaje."
                }
                require(attachment.serverOrigin.trimEnd('/') == routeServerOrigin.trimEnd('/')) {
                    "El GIF pertenece a otro servidor."
                }
                require(attachment.localAccountId == conversationScope.second) {
                    "El GIF pertenece a otra cuenta."
                }
                insertMessageGif(database, attachment)
            }
            if (!alreadyDeletedForEveryone &&
                (deliveryState == "PENDING" || deliveryState == "QUEUED")) {
                val pendingValues = ContentValues().apply {
                    put("message_id", messageId)
                    put("route_server_origin", routeServerOrigin)
                    put("encrypted_envelope", pendingEnvelope)
                    put("created_at", createdAt)
                }
                database.insertOrThrow("pending_packets", null, pendingValues)
            }
            database.execSQL(
                "UPDATE conversations SET last_activity_at = ? WHERE conversation_id = ?",
                arrayOf<Any>(createdAt, conversationId)
            )
            database.setTransactionSuccessful()
            return true
        } finally {
            database.endTransaction()
        }
    }

    fun getOrCreateDefaultStickerPack(
        conversationId: String,
        localAccountId: String
    ): StickerPack {
        val database = requireDatabase()
        val scope = stickerConversationScope(database, conversationId, localAccountId)
        ensureServer(scope.first)
        database.beginTransaction()
        try {
            val existing = database.rawQuery(
                """
                SELECT pack_id FROM sticker_packs
                WHERE route_server_origin = ? AND local_account_id = ? AND name = ?
                """.trimIndent(),
                arrayOf(scope.first, localAccountId, DEFAULT_STICKER_PACK_NAME)
            ).use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
            val packId = existing ?: UUID.randomUUID().toString().also { id ->
                database.insertOrThrow(
                    "sticker_packs",
                    null,
                    ContentValues().apply {
                        put("pack_id", id)
                        put("route_server_origin", scope.first)
                        put("local_account_id", localAccountId)
                        put("name", DEFAULT_STICKER_PACK_NAME)
                        put("created_at", System.currentTimeMillis())
                    }
                )
            }
            database.setTransactionSuccessful()
            return StickerPack(
                id = packId,
                name = DEFAULT_STICKER_PACK_NAME,
                serverOrigin = scope.first,
                localAccountId = localAccountId
            )
        } finally {
            database.endTransaction()
        }
    }

    fun conversationServerOrigin(conversationId: String, localAccountId: String): String =
        stickerConversationScope(
            requireDatabase(),
            conversationId,
            localAccountId
        ).first

    fun saveStickerAsset(
        conversationId: String,
        localAccountId: String,
        packId: String,
        stickerId: String,
        filePath: String,
        image: StickerImage
    ): LocalSticker {
        requireUuid(stickerId)
        require(filePath == "packs/$packId/$stickerId.png" && image.format == "PNG") {
            "La referencia del archivo local del sticker no coincide."
        }
        validateStickerMetadata(filePath, image.format, image.width, image.height, image.sha256)
        require(image.bytes.size.toLong() > 0) { "El sticker no contiene datos." }
        require(ChatMessagePayload.sha256(image.bytes) == image.sha256) {
            "El hash del sticker local no coincide."
        }
        val database = requireDatabase()
        val scope = stickerConversationScope(database, conversationId, localAccountId)
        database.beginTransaction()
        try {
            val packExists = database.rawQuery(
                """
                SELECT 1 FROM sticker_packs
                WHERE pack_id = ? AND route_server_origin = ? AND local_account_id = ?
                """.trimIndent(),
                arrayOf(packId, scope.first, localAccountId)
            ).use { cursor -> cursor.moveToFirst() }
            require(packExists) { "El paquete de stickers no existe en esta cuenta." }
            database.insertOrThrow(
                "sticker_assets",
                null,
                ContentValues().apply {
                    put("sticker_id", stickerId)
                    put("pack_id", packId)
                    put("file_path", filePath)
                    put("format", image.format)
                    put("width", image.width)
                    put("height", image.height)
                    put("sha256", image.sha256)
                    put("size_bytes", image.bytes.size.toLong())
                    put("created_at", System.currentTimeMillis())
                    put("sort_order", 0)
                }
            )
            database.setTransactionSuccessful()
            return LocalSticker(
                id = stickerId,
                packId = packId,
                serverOrigin = scope.first,
                localAccountId = localAccountId,
                filePath = filePath,
                format = image.format,
                width = image.width,
                height = image.height,
                sha256 = image.sha256,
                sizeBytes = image.bytes.size.toLong()
            )
        } finally {
            database.endTransaction()
        }
    }

    fun stickersForConversation(
        conversationId: String,
        localAccountId: String
    ): List<LocalSticker> {
        val database = requireDatabase()
        val scope = stickerConversationScope(database, conversationId, localAccountId)
        return database.rawQuery(
            """
            SELECT s.sticker_id, s.pack_id, p.route_server_origin, p.local_account_id,
                   s.file_path, s.format, s.width, s.height, s.sha256, s.size_bytes
            FROM sticker_assets s
            JOIN sticker_packs p ON p.pack_id = s.pack_id
            WHERE p.route_server_origin = ? AND p.local_account_id = ?
            ORDER BY s.created_at DESC, s.sort_order, s.sticker_id
            """.trimIndent(),
            arrayOf(scope.first, localAccountId)
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.toLocalSticker())
            }
        }
    }

    fun stickerForConversation(
        conversationId: String,
        localAccountId: String,
        stickerId: String
    ): LocalSticker? {
        val database = requireDatabase()
        val scope = stickerConversationScope(database, conversationId, localAccountId)
        return database.rawQuery(
            """
            SELECT s.sticker_id, s.pack_id, p.route_server_origin, p.local_account_id,
                   s.file_path, s.format, s.width, s.height, s.sha256, s.size_bytes
            FROM sticker_assets s
            JOIN sticker_packs p ON p.pack_id = s.pack_id
            WHERE s.sticker_id = ? AND p.route_server_origin = ? AND p.local_account_id = ?
            """.trimIndent(),
            arrayOf(stickerId, scope.first, localAccountId)
        ).use { cursor ->
            if (cursor.moveToFirst()) cursor.toLocalSticker() else null
        }
    }

    fun saveGifAsset(
        conversationId: String,
        localAccountId: String,
        gifId: String,
        filePath: String,
        image: GifImage
    ): LocalGif {
        requireUuid(gifId)
        require(filePath == "library/$gifId.gif") {
            "La referencia del archivo GIF no coincide."
        }
        validateGifMetadata(filePath, image.width, image.height, image.sha256, image.bytes.size.toLong())
        require(ChatMessagePayload.sha256(image.bytes) == image.sha256) {
            "El hash del GIF local no coincide."
        }
        val database = requireDatabase()
        val scope = stickerConversationScope(database, conversationId, localAccountId)
        database.insertOrThrow(
            "gif_assets",
            null,
            ContentValues().apply {
                put("gif_id", gifId)
                put("route_server_origin", scope.first)
                put("local_account_id", localAccountId)
                put("file_path", filePath)
                put("width", image.width)
                put("height", image.height)
                put("sha256", image.sha256)
                put("size_bytes", image.bytes.size.toLong())
                put("created_at", System.currentTimeMillis())
            }
        )
        return LocalGif(
            id = gifId,
            serverOrigin = scope.first,
            localAccountId = localAccountId,
            filePath = filePath,
            width = image.width,
            height = image.height,
            sha256 = image.sha256,
            sizeBytes = image.bytes.size.toLong()
        )
    }

    fun gifsForConversation(conversationId: String, localAccountId: String): List<LocalGif> {
        val scope = stickerConversationScope(
            requireDatabase(),
            conversationId,
            localAccountId
        )
        return requireDatabase().rawQuery(
            """
            SELECT gif_id, route_server_origin, local_account_id, file_path,
                   width, height, sha256, size_bytes
            FROM gif_assets
            WHERE route_server_origin = ? AND local_account_id = ?
            ORDER BY created_at DESC, gif_id
            """.trimIndent(),
            arrayOf(scope.first, localAccountId)
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.toLocalGif())
            }
        }
    }

    fun gifForConversation(
        conversationId: String,
        localAccountId: String,
        gifId: String
    ): LocalGif? {
        val scope = stickerConversationScope(
            requireDatabase(),
            conversationId,
            localAccountId
        )
        return requireDatabase().rawQuery(
            """
            SELECT gif_id, route_server_origin, local_account_id, file_path,
                   width, height, sha256, size_bytes
            FROM gif_assets
            WHERE gif_id = ? AND route_server_origin = ? AND local_account_id = ?
            """.trimIndent(),
            arrayOf(gifId, scope.first, localAccountId)
        ).use { cursor ->
            if (cursor.moveToFirst()) cursor.toLocalGif() else null
        }
    }

    fun messageGif(messageId: String, localAccountId: String): StoredMessageGif? =
        requireDatabase().rawQuery(
            """
            SELECT message_id, route_server_origin, local_account_id, file_path,
                   width, height, sha256, size_bytes, gif_id
            FROM message_gif_attachments
            WHERE message_id = ? AND local_account_id = ?
            """.trimIndent(),
            arrayOf(messageId, localAccountId)
        ).use { cursor ->
            if (!cursor.moveToFirst()) null
            else StoredMessageGif(
                messageId = cursor.getString(0),
                serverOrigin = cursor.getString(1),
                localAccountId = cursor.getString(2),
                filePath = cursor.getString(3),
                width = cursor.getInt(4),
                height = cursor.getInt(5),
                sha256 = cursor.getString(6),
                sizeBytes = cursor.getLong(7),
                gifId = if (cursor.isNull(8)) null else cursor.getString(8)
            )
        }

    private fun insertMessageGif(database: SQLiteDatabase, attachment: StoredMessageGif) {
        validateGifMetadata(
            attachment.filePath,
            attachment.width,
            attachment.height,
            attachment.sha256,
            attachment.sizeBytes
        )
        require(
            if (attachment.gifId == null) attachment.filePath.startsWith("received/")
            else attachment.filePath == "library/${attachment.gifId}.gif"
        ) { "La ruta del GIF no coincide con su origen." }
        require(attachment.localAccountId.isNotBlank()) {
            "La referencia del GIF no tiene una cuenta local."
        }
        attachment.gifId?.let(::requireUuid)
        database.insertOrThrow(
            "message_gif_attachments",
            null,
            ContentValues().apply {
                put("message_id", attachment.messageId)
                put("route_server_origin", attachment.serverOrigin.trimEnd('/'))
                put("local_account_id", attachment.localAccountId)
                put("file_path", attachment.filePath)
                put("width", attachment.width)
                put("height", attachment.height)
                put("sha256", attachment.sha256)
                put("size_bytes", attachment.sizeBytes)
                attachment.gifId?.let { put("gif_id", it) }
            }
        )
    }

    fun messageSticker(messageId: String, localAccountId: String): StoredMessageSticker? =
        requireDatabase().rawQuery(
            """
            SELECT message_id, route_server_origin, local_account_id, file_path,
                   format, width, height, sha256, size_bytes, sticker_id
            FROM message_sticker_attachments
            WHERE message_id = ? AND local_account_id = ?
            """.trimIndent(),
            arrayOf(messageId, localAccountId)
        ).use { cursor ->
            if (!cursor.moveToFirst()) null
            else StoredMessageSticker(
                messageId = cursor.getString(0),
                serverOrigin = cursor.getString(1),
                localAccountId = cursor.getString(2),
                filePath = cursor.getString(3),
                format = cursor.getString(4),
                width = cursor.getInt(5),
                height = cursor.getInt(6),
                sha256 = cursor.getString(7),
                sizeBytes = cursor.getLong(8),
                stickerId = if (cursor.isNull(9)) null else cursor.getString(9)
            )
        }

    private fun insertMessageSticker(
        database: SQLiteDatabase,
        attachment: StoredMessageSticker
    ) {
        require(
            if (attachment.stickerId == null) attachment.filePath.startsWith("received/")
            else attachment.filePath.startsWith("packs/")
        ) { "La ruta del sticker no coincide con su origen." }
        validateStickerMetadata(
            attachment.filePath,
            attachment.format,
            attachment.width,
            attachment.height,
            attachment.sha256
        )
        require(attachment.localAccountId.isNotBlank()) {
            "La referencia del sticker no tiene una cuenta local."
        }
        database.insertOrThrow(
            "message_sticker_attachments",
            null,
            ContentValues().apply {
                put("message_id", attachment.messageId)
                put("route_server_origin", attachment.serverOrigin.trimEnd('/'))
                put("local_account_id", attachment.localAccountId)
                put("file_path", attachment.filePath)
                put("format", attachment.format)
                put("width", attachment.width)
                put("height", attachment.height)
                put("sha256", attachment.sha256)
                put("size_bytes", attachment.sizeBytes)
                attachment.stickerId?.let { put("sticker_id", it) }
            }
        )
    }

    private fun stickerConversationScope(
        database: SQLiteDatabase,
        conversationId: String,
        localAccountId: String
    ): Pair<String, String> =
        database.rawQuery(
            """
            SELECT route_server_origin FROM conversations
            WHERE conversation_id = ? AND local_account_id = ?
            """.trimIndent(),
            arrayOf(conversationId, localAccountId)
        ).use { cursor ->
            check(cursor.moveToFirst()) {
                "No existe la conversación local para esta cuenta."
            }
            cursor.getString(0).trimEnd('/') to localAccountId
        }

    private fun requireUuid(value: String) {
        require(UUID.fromString(value).toString().equals(value, ignoreCase = true)) {
            "El identificador del sticker no es válido."
        }
    }

    private fun validateStickerMetadata(
        filePath: String,
        format: String,
        width: Int,
        height: Int,
        sha256: String
    ) {
        require(
            filePath.matches(
                Regex(
                    "(?:packs/[0-9a-fA-F-]{36}/[0-9a-fA-F-]{36}\\.png|" +
                        "received/[0-9a-fA-F-]{36}\\.(?:png|webp))"
                )
            )
        ) { "La ruta local del sticker no es válida." }
        require(format == "PNG" || format == "WEBP") {
            "El formato local del sticker no es válido."
        }
        require(width in 1..512 && height in 1..512) {
            "Las dimensiones del sticker no son válidas."
        }
        require(sha256.matches(Regex("[0-9a-f]{64}"))) {
            "El hash del sticker no es válido."
        }
    }

    private fun android.database.Cursor.toLocalSticker() = LocalSticker(
        id = getString(0),
        packId = getString(1),
        serverOrigin = getString(2),
        localAccountId = getString(3),
        filePath = getString(4),
        format = getString(5),
        width = getInt(6),
        height = getInt(7),
        sha256 = getString(8),
        sizeBytes = getLong(9)
    )

    private fun android.database.Cursor.toLocalGif() = LocalGif(
        id = getString(0),
        serverOrigin = getString(1),
        localAccountId = getString(2),
        filePath = getString(3),
        width = getInt(4),
        height = getInt(5),
        sha256 = getString(6),
        sizeBytes = getLong(7)
    )

    private fun validateGifMetadata(
        filePath: String,
        width: Int,
        height: Int,
        sha256: String,
        sizeBytes: Long
    ) {
        require(
            filePath.matches(
                Regex(
                    "(?:library/[0-9a-fA-F-]{36}\\.gif|" +
                        "received/[0-9a-fA-F-]{36}\\.gif)"
                )
            )
        ) { "La ruta local del GIF no es válida." }
        require(width in 1..1280 && height in 1..1280 && width.toLong() * height <= 1_228_800L) {
            "Las dimensiones del GIF no son válidas."
        }
        require(sha256.matches(Regex("[0-9a-f]{64}"))) {
            "El hash del GIF no es válido."
        }
        require(sizeBytes > 0) { "El GIF no contiene datos." }
    }

    fun updateConversationSettings(conversationId: String, settings: ConversationSettings) {
        val values = ContentValues().apply {
            put("e2ee_enabled", if (settings.e2eeEnabled) 1 else 0)
            put("notifications_enabled", if (settings.notificationsEnabled) 1 else 0)
            put("notification_sound_uri", settings.notificationSoundUri)
            put("vibration_enabled", if (settings.vibrationEnabled) 1 else 0)
            put("persistence_mode", settings.persistenceMode.databaseValue)
            put("video_compression_mode", settings.videoCompressionMode.databaseValue)
            put("audio_transfer_mode", settings.audioTransferMode.databaseValue)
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

    fun saveFileTransfer(transfer: LocalFileTransfer) {
        requireUuid(transfer.transferId)
        require(transfer.fileSize in 1..3L * 1024 * 1024 * 1024)
        val values = ContentValues().apply {
            put("transfer_id", transfer.transferId)
            put("route_server_origin", transfer.serverOrigin.trimEnd('/'))
            put("local_account_id", transfer.localAccountId)
            put("conversation_id", transfer.conversationId)
            put("remote_identity_id", transfer.remoteIdentityId)
            put("remote_device_id", transfer.remoteDeviceId)
            put("file_name", transfer.fileName)
            put("mime_type", transfer.mimeType)
            put("file_size", transfer.fileSize)
            put("total_chunks", transfer.totalChunks)
            put("chunk_size", transfer.chunkSize)
            put("file_sha256", transfer.fileSha256)
            put("direction", transfer.direction)
            put("state", transfer.state)
            put("private_path", transfer.privatePath)
            put("audio_path", transfer.audioFilePath)
            put("audio_file_size", transfer.audioFileSize)
            put("audio_duration_ms", transfer.audioDurationMs)
            put("audio_bitrate", transfer.audioBitrate)
            put("audio_sample_rate", transfer.audioSampleRate)
            put("audio_channel_count", transfer.audioChannelCount)
            put("audio_file_sha256", transfer.audioFileSha256)
            put("audio_is_zip", if (transfer.audioIsZip) 1 else 0)
            put("created_at", transfer.createdAt)
            put("updated_at", transfer.updatedAt)
        }
        val database = requireDatabase()
        val existing = database.update(
            "file_transfers",
            values,
            "transfer_id = ? AND route_server_origin = ? AND local_account_id = ?",
            arrayOf(transfer.transferId, transfer.serverOrigin.trimEnd('/'), transfer.localAccountId)
        )
        if (existing == 0) database.insertOrThrow("file_transfers", null, values)
    }

    fun fileTransfers(
        serverOrigin: String,
        localAccountId: String,
        conversationId: String? = null
    ): List<LocalFileTransfer> {
        val args = mutableListOf(serverOrigin.trimEnd('/'), localAccountId)
        val conversationFilter = if (conversationId == null) "" else {
            args += conversationId
            " AND conversation_id = ?"
        }
        return requireDatabase().rawQuery(
            """
            SELECT transfer_id, route_server_origin, local_account_id, conversation_id,
                   remote_identity_id, remote_device_id, file_name, mime_type, file_size,
                   total_chunks, chunk_size, file_sha256, direction, state, private_path,
                   created_at, updated_at, audio_path, audio_file_size, audio_duration_ms,
                   audio_bitrate, audio_sample_rate, audio_channel_count, audio_file_sha256,
                   audio_is_zip
            FROM file_transfers
            WHERE route_server_origin = ? AND local_account_id = ?$conversationFilter
            ORDER BY created_at DESC
            """.trimIndent(),
            args.toTypedArray()
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.toLocalFileTransfer())
            }
        }
    }

    fun fileTransfer(
        transferId: String,
        serverOrigin: String,
        localAccountId: String
    ): LocalFileTransfer? = requireDatabase().rawQuery(
        """
        SELECT transfer_id, route_server_origin, local_account_id, conversation_id,
               remote_identity_id, remote_device_id, file_name, mime_type, file_size,
               total_chunks, chunk_size, file_sha256, direction, state, private_path,
               created_at, updated_at, audio_path, audio_file_size, audio_duration_ms,
               audio_bitrate, audio_sample_rate, audio_channel_count, audio_file_sha256,
               audio_is_zip
        FROM file_transfers
        WHERE transfer_id = ? AND route_server_origin = ? AND local_account_id = ?
        """.trimIndent(),
        arrayOf(transferId, serverOrigin.trimEnd('/'), localAccountId)
    ).use { if (it.moveToFirst()) it.toLocalFileTransfer() else null }

    fun saveFileTransferChunk(transferId: String, index: Int, sha256: String) {
        val values = ContentValues().apply {
            put("transfer_id", transferId)
            put("chunk_index", index)
            put("chunk_sha256", sha256)
        }
        requireDatabase().insertWithOnConflict(
            "file_transfer_chunks",
            null,
            values,
            SQLiteDatabase.CONFLICT_REPLACE
        )
    }

    fun fileTransferChunks(transferId: String): List<Int> =
        requireDatabase().rawQuery(
            "SELECT chunk_index FROM file_transfer_chunks WHERE transfer_id = ? ORDER BY chunk_index",
            arrayOf(transferId)
        ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getInt(0)) } }

    fun fileTransferChunkCount(transferId: String): Int =
        requireDatabase().rawQuery(
            "SELECT COUNT(*) FROM file_transfer_chunks WHERE transfer_id = ?",
            arrayOf(transferId)
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getInt(0) else 0 }

    fun clearFileTransferChunks(transferId: String) {
        requireDatabase().delete("file_transfer_chunks", "transfer_id = ?", arrayOf(transferId))
    }

    fun replaceFileTransferChunks(transferId: String, indexes: List<Int>) {
        val database = requireDatabase()
        database.beginTransaction()
        try {
            database.delete("file_transfer_chunks", "transfer_id = ?", arrayOf(transferId))
            indexes.distinct().forEach { index ->
                require(index >= 0)
                val values = ContentValues().apply {
                    put("transfer_id", transferId)
                    put("chunk_index", index)
                    put("chunk_sha256", "")
                }
                database.insertOrThrow("file_transfer_chunks", null, values)
            }
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
    }

    fun fileTransferChunkHash(transferId: String, index: Int): String? =
        requireDatabase().rawQuery(
            "SELECT chunk_sha256 FROM file_transfer_chunks WHERE transfer_id = ? AND chunk_index = ?",
            arrayOf(transferId, index.toString())
        ).use { if (it.moveToFirst()) it.getString(0) else null }

    fun deleteFileTransfer(transfer: LocalFileTransfer) {
        val database = requireDatabase()
        database.delete("file_transfer_chunks", "transfer_id = ?", arrayOf(transfer.transferId))
        database.delete(
            "file_transfers",
            "transfer_id = ? AND route_server_origin = ? AND local_account_id = ?",
            arrayOf(transfer.transferId, transfer.serverOrigin.trimEnd('/'), transfer.localAccountId)
        )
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

    fun updateDeliveryState(
        messageId: String,
        deliveryState: String,
        deliveryDiagnostic: String? = null,
        acceptedAt: Long? = null,
        deliveredAt: Long? = null
    ) {
        require(deliveryState in DELIVERY_STATES) { "Estado de entrega no válido." }
        val database = requireDatabase()
        database.beginTransaction()
        try {
            val values = ContentValues().apply {
                put("delivery_state", deliveryState)
                deliveryDiagnostic?.let { put("delivery_diagnostic", it) }
                acceptedAt?.let { put("accepted_at", it) }
                deliveredAt?.let { put("delivered_at", it) }
            }

            check(database.update("messages", values, "message_id = ?", arrayOf(messageId)) == 1) {
                "El mensaje local no existe."
            }
            if (deliveryState == "DELIVERED" || deliveryState == "FAILED") {
                database.delete("pending_packets", "message_id = ?", arrayOf(messageId))
            }
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
    }

    fun markAccepted(
        messageId: String,
        acceptedAt: Long,
        deliveryDiagnostic: String
    ) {
        val updated = requireDatabase().update(
            "messages",
            ContentValues().apply {
                put("delivery_state", "SENT")
                put("accepted_at", acceptedAt)
                put("delivery_diagnostic", deliveryDiagnostic)
            },
            "message_id = ? AND delivery_state IN ('PENDING', 'SENDING', 'QUEUED', 'SENT')",
            arrayOf(messageId)
        )
        if (updated == 0) {
            val exists = requireDatabase().rawQuery(
                "SELECT 1 FROM messages WHERE message_id = ? AND delivery_state = 'DELIVERED'",
                arrayOf(messageId)
            ).use { cursor -> cursor.moveToFirst() }
            check(exists) { "El mensaje local no existe." }
        }
    }

    fun markMessageRead(messageId: String, readAt: Long = System.currentTimeMillis()) {
        check(
            requireDatabase().update(
                "messages",
                ContentValues().apply { put("read_at", readAt) },
                "message_id = ?",
                arrayOf(messageId)
            ) == 1
        ) { "El mensaje local no existe." }
    }

    fun nextMessageSequence(conversationId: String, senderDeviceId: String): Long {
        val database = requireDatabase()
        database.beginTransaction()
        try {
            val cursor = database.rawQuery(
                """
                SELECT next_sequence FROM message_sequences
                WHERE conversation_id = ? AND sender_device_id = ?
                """.trimIndent(),
                arrayOf(conversationId, senderDeviceId)
            )
            val current = cursor.use { rows ->
                if (rows.moveToFirst()) rows.getLong(0) else 0L
            }
            val next = current + 1L
            val values = ContentValues().apply {
                put("conversation_id", conversationId)
                put("sender_device_id", senderDeviceId)
                put("next_sequence", next)
            }
            val updated = database.update(
                "message_sequences",
                values,
                "conversation_id = ? AND sender_device_id = ?",
                arrayOf(conversationId, senderDeviceId)
            )
            if (updated == 0) {
                database.insertOrThrow("message_sequences", null, values)
            }
            database.setTransactionSuccessful()
            return next
        } finally {
            database.endTransaction()
        }
    }

    fun conversationIdForMessage(messageId: String): String? = requireDatabase().rawQuery(
        "SELECT conversation_id FROM messages WHERE message_id = ?",
        arrayOf(messageId)
    ).use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0) else null
    }

    fun isMessageMarkedDeleted(messageId: String): Boolean =
        requireDatabase().rawQuery(
            "SELECT 1 FROM remote_message_deletions WHERE message_id = ?",
            arrayOf(messageId)
        ).use { cursor -> cursor.moveToFirst() }

    fun deleteMessageLocally(
        conversationId: String,
        messageId: String,
        localAccountId: String
    ) {
        val database = requireDatabase()
        database.beginTransaction()
        try {
            val exists = database.rawQuery(
                """
                SELECT 1 FROM messages m
                JOIN conversations c ON c.conversation_id = m.conversation_id
                WHERE m.message_id = ? AND m.conversation_id = ?
                  AND c.local_account_id = ?
                """.trimIndent(),
                arrayOf(messageId, conversationId, localAccountId)
            ).use { cursor -> cursor.moveToFirst() }
            check(exists) { "El mensaje ya no existe en este chat." }
            database.delete("pending_packets", "message_id = ?", arrayOf(messageId))
            check(
                database.delete(
                    "messages",
                    "message_id = ? AND conversation_id = ?",
                    arrayOf(messageId, conversationId)
                ) == 1
            ) { "No se pudo eliminar el mensaje de este dispositivo." }
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
    }

    fun applyMessageDeletion(
        messageId: String,
        conversationId: String,
        localAccountId: String,
        senderIdentityId: String,
        senderDeviceId: String,
        clientCreatedAt: Long,
        deletedAt: Long,
        isMine: Boolean
    ) {
        val database = requireDatabase()
        database.beginTransaction()
        try {
            val conversationExists = database.rawQuery(
                """
                SELECT 1 FROM conversations
                WHERE conversation_id = ? AND local_account_id = ?
                """.trimIndent(),
                arrayOf(conversationId, localAccountId)
            ).use { cursor -> cursor.moveToFirst() }
            check(conversationExists) { "La eliminación pertenece a otro chat o cuenta." }
            val current = database.rawQuery(
                """
                SELECT m.conversation_id, m.sender_identity_ref, m.sender_is_local,
                       m.client_created_at
                FROM messages m WHERE m.message_id = ?
                """.trimIndent(),
                arrayOf(messageId)
            ).use { cursor ->
                if (!cursor.moveToFirst()) null else {
                    listOf(
                        cursor.getString(0),
                        cursor.getString(1),
                        cursor.getInt(2).toString(),
                        cursor.getLong(3).toString()
                    )
                }
            }
            if (current != null) {
                val senderMatches = if (isMine) {
                    current[2] == "1"
                } else {
                    current[1] == senderIdentityId
                }
                check(
                    current[0] == conversationId &&
                        senderMatches &&
                        current[3].toLong() == clientCreatedAt
                ) { "La solicitud no coincide con el mensaje original." }
            }
            database.insertWithOnConflict(
                "remote_message_deletions",
                null,
                ContentValues().apply {
                    put("message_id", messageId)
                    put("sender_identity_id", senderIdentityId)
                    put("client_created_at", clientCreatedAt)
                    put("deleted_at", deletedAt)
                },
                SQLiteDatabase.CONFLICT_REPLACE
            )
            if (current != null) {
                database.update(
                    "messages",
                    ContentValues().apply {
                        put("plaintext", DELETED_MESSAGE_PLACEHOLDER)
                        put("encrypted_envelope", byteArrayOf())
                        put("deleted_for_everyone", 1)
                        putNull("delivery_diagnostic")
                    },
                    "message_id = ?",
                    arrayOf(messageId)
                )
                database.delete("pending_packets", "message_id = ?", arrayOf(messageId))
                database.delete(
                    "message_sticker_attachments",
                    "message_id = ?",
                    arrayOf(messageId)
                )
                database.delete("message_gif_attachments", "message_id = ?", arrayOf(messageId))
            } else {
                database.insertOrThrow(
                    "messages",
                    null,
                    ContentValues().apply {
                        put("message_id", messageId)
                        put("conversation_id", conversationId)
                        put("sender_identity_ref", senderIdentityId)
                        put("sender_device_id", senderDeviceId)
                        put("sender_is_local", if (isMine) 1 else 0)
                        put("created_at", clientCreatedAt)
                        put("client_created_at", clientCreatedAt)
                        put("plaintext", DELETED_MESSAGE_PLACEHOLDER)
                        put("encrypted_envelope", byteArrayOf())
                        put("encryption_mode", MessageEncryptionMode.PLAINTEXT.databaseValue)
                        put("deleted_for_everyone", 1)
                        put("delivery_state", "DELIVERED")
                    }
                )
            }
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
    }

    fun conversationForPeerIdentity(
        localAccountId: String,
        peerIdentityId: String
    ): LocalConversation? = conversations(localAccountId).firstOrNull {
        it.peerIdentityId == peerIdentityId
    }

    fun deleteSelfConversations(localAccountId: String, localIdentityId: String): List<String> {
        require(localAccountId.isNotBlank()) { "La cuenta local es obligatoria." }
        require(localIdentityId.isNotBlank()) { "La identidad local es obligatoria." }
        val database = requireDatabase()
        database.beginTransaction()
        try {
            val conversationIds = database.rawQuery(
                """
                SELECT conversation_id
                FROM conversations
                WHERE local_account_id = ? AND kind = 'DIRECT' AND peer_identity_id = ?
                """.trimIndent(),
                arrayOf(localAccountId, localIdentityId)
            ).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) add(cursor.getString(0))
                }
            }
            conversationIds.forEach { conversationId ->
                val messageIds = database.rawQuery(
                    "SELECT message_id FROM messages WHERE conversation_id = ?",
                    arrayOf(conversationId)
                ).use { cursor ->
                    buildList {
                        while (cursor.moveToNext()) add(cursor.getString(0))
                    }
                }
                database.delete(
                    "conversations",
                    "conversation_id = ? AND local_account_id = ?",
                    arrayOf(conversationId, localAccountId)
                )
                messageIds.forEach { messageId ->
                    database.delete(
                        "remote_message_deletions",
                        "message_id = ?",
                        arrayOf(messageId)
                    )
                }
                database.delete(
                    "history_message_changes",
                    "conversation_id = ? AND local_account_id = ?",
                    arrayOf(conversationId, localAccountId)
                )
                database.delete(
                    "file_transfers",
                    "conversation_id = ? AND local_account_id = ?",
                    arrayOf(conversationId, localAccountId)
                )
            }
            database.setTransactionSuccessful()
            return conversationIds
        } finally {
            database.endTransaction()
        }
    }

    fun senderDisplayName(conversationId: String, identityRef: String): String? =
        requireDatabase().rawQuery(
            """
            SELECT COALESCE(
                NULLIF(profile.local_name, ''),
                CASE WHEN profile.username <> '' THEN '~ ' || profile.username END,
                NULLIF(c.email, ''),
                'Contacto'
            )
            FROM conversation_members m
            JOIN contacts c
              ON c.identity_ref = m.identity_ref
             AND c.server_origin = m.server_origin
            JOIN conversations conversation
              ON conversation.conversation_id = m.conversation_id
            LEFT JOIN contact_profiles profile
              ON profile.local_account_id = conversation.local_account_id
             AND profile.server_origin = c.server_origin
             AND profile.remote_user_id = c.remote_user_id
            WHERE m.conversation_id = ? AND m.identity_ref = ?
            LIMIT 1
            """.trimIndent(),
            arrayOf(conversationId, identityRef)
        ).use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }

    fun conversations(localAccountId: String? = null): List<LocalConversation> {
        val query = """
            SELECT c.conversation_id, c.title, c.kind, c.last_activity_at,
                   COALESCE(
                       (
                           SELECT CASE WHEN call_log.created_at >= COALESCE(
                               (SELECT MAX(m.client_created_at) FROM messages m
                                WHERE m.conversation_id = c.conversation_id),
                               0
                           ) THEN 'Llamada perdida' END
                           FROM call_logs call_log
                           WHERE call_log.conversation_id = c.conversation_id
                           ORDER BY call_log.created_at DESC
                           LIMIT 1
                       ),
                       (SELECT m.plaintext FROM messages m
                        WHERE m.conversation_id = c.conversation_id
                        ORDER BY m.client_created_at DESC LIMIT 1)
                   ) AS last_message,
                   c.peer_remote_user_id, c.peer_identity_id, c.peer_device_id,
                   c.persistence_mode,
                   c.e2ee_enabled, c.notifications_enabled,
                   c.notification_sound_uri, c.vibration_enabled, c.video_compression_mode,
                   c.audio_transfer_mode,
                   (SELECT COUNT(*) FROM messages unread
                    WHERE unread.conversation_id = c.conversation_id
                      AND unread.sender_is_local = 0
                      AND unread.deleted_for_everyone = 0
                      AND unread.read_at IS NULL) AS unread_count,
                   (SELECT profile.username FROM contact_profiles profile
                    WHERE profile.local_account_id = c.local_account_id
                      AND profile.server_origin = c.route_server_origin
                      AND profile.remote_user_id = c.peer_remote_user_id
                    LIMIT 1) AS peer_username,
                   (SELECT profile.email FROM contact_profiles profile
                    WHERE profile.local_account_id = c.local_account_id
                      AND profile.server_origin = c.route_server_origin
                      AND profile.remote_user_id = c.peer_remote_user_id
                    LIMIT 1) AS peer_email,
                   (SELECT profile.local_name FROM contact_profiles profile
                    WHERE profile.local_account_id = c.local_account_id
                      AND profile.server_origin = c.route_server_origin
                      AND profile.remote_user_id = c.peer_remote_user_id
                    LIMIT 1) AS local_contact_name,
                   c.route_server_origin
            FROM conversations c
            ${if (localAccountId == null) "" else "WHERE c.local_account_id = ?"}
            ORDER BY c.last_activity_at DESC
            """.trimIndent()
        val cursor = requireDatabase().rawQuery(
            query,
            localAccountId?.let { arrayOf(it) } ?: emptyArray()
        )
        return cursor.use { rows ->
            buildList {
                while (rows.moveToNext()) {
                    val group = rows.getString(2) == "GROUP"
                    val username = if (rows.isNull(16)) null else rows.getString(16)
                        .takeIf(String::isNotBlank)
                    val email = if (rows.isNull(17)) null else rows.getString(17)
                        .takeIf(String::isNotBlank)
                    val localName = if (rows.isNull(18)) null else rows.getString(18)
                        .takeIf(String::isNotBlank)
                    add(
                        LocalConversation(
                            id = rows.getString(0),
                            title = when {
                                group -> rows.getString(1)
                                localName != null -> localName
                                username != null -> "~ $username"
                                else -> email ?: "Contacto"
                            },
                            group = group,
                            lastMessage = if (rows.isNull(4)) null else rows.getString(4),
                            lastActivityAt = rows.getLong(3),
                            remoteUserId = if (rows.isNull(5)) null else rows.getString(5),
                            peerIdentityId = if (rows.isNull(6)) null else rows.getString(6),
                            peerDeviceId = if (rows.isNull(7)) null else rows.getString(7),
                            persistenceMode = MessagePersistenceMode.fromDatabase(rows.getString(8)),
                            e2eeEnabled = rows.getInt(9) == 1,
                            notificationsEnabled = rows.getInt(10) == 1,
                            notificationSoundUri = if (rows.isNull(11)) null else rows.getString(11),
                            vibrationEnabled = rows.getInt(12) == 1,
                            videoCompressionMode = VideoCompressionMode.fromDatabase(rows.getString(13)),
                            audioTransferMode = AudioTransferMode.fromDatabase(rows.getString(14)),
                            unreadCount = rows.getInt(15),
                            peerUsername = username,
                            peerEmail = email,
                            localContactName = localName,
                            routeServerOrigin = if (rows.isNull(19)) null else rows.getString(19)
                        )
                    )
                }
            }
        }
    }

    fun exportHistorySnapshot(
                    localAccountId: String,
                    localIdentityId: String,
                    snapshotId: String = UUID.randomUUID().toString()
                ): HistorySnapshot {
                    require(localAccountId.isNotBlank()) { "La cuenta local es obligatoria." }
                    require(localIdentityId.isNotBlank()) { "La identidad local es obligatoria." }
                    val database = requireDatabase()
                    val retentionCutoff = System.currentTimeMillis() - HISTORY_CHANGE_RETENTION_MILLIS
                    database.delete(
                        "history_message_changes",
                        "changed_at < ?",
                        arrayOf(retentionCutoff.toString())
                    )
                    database.beginTransactionNonExclusive()
                    try {
                        val cutoffCursor = database.rawQuery(
                            "SELECT COALESCE(MAX(cursor), 0) FROM history_message_changes",
                            null
                        ).use { cursor ->
                            check(cursor.moveToFirst()) { "No se pudo capturar el cursor de historial." }
                            cursor.getLong(0)
                        }
                        val conversationRecords = database.rawQuery(
                            """
                            SELECT conversation_id, route_server_origin, kind, title,
                                   peer_identity_id, peer_device_id
                            FROM conversations
                            WHERE local_account_id = ?
                              AND (peer_identity_id IS NULL OR peer_identity_id != ?)
                            ORDER BY conversation_id
                            """.trimIndent(),
                            arrayOf(localAccountId, localIdentityId)
                        ).use { rows ->
                            buildList {
                                while (rows.moveToNext()) {
                                    val conversationId = rows.getString(0)
                                    val members = database.rawQuery(
                                        """
                                        SELECT server_origin, identity_ref
                                        FROM conversation_members
                                        WHERE conversation_id = ?
                                        ORDER BY server_origin, identity_ref
                                        """.trimIndent(),
                                        arrayOf(conversationId)
                                    ).use { memberRows ->
                                        buildList {
                                            while (memberRows.moveToNext()) {
                                                add("${memberRows.getString(0)}|${memberRows.getString(1)}")
                                            }
                                        }
                                    }
                                    add(
                                        HistorySnapshotConversation(
                                            conversationId = conversationId,
                                            serverOrigin = rows.getString(1),
                                            kind = rows.getString(2),
                                            title = rows.getString(3),
                                            peerIdentityId = if (rows.isNull(4)) null else rows.getString(4),
                                            peerDeviceId = if (rows.isNull(5)) null else rows.getString(5),
                                            members = members
                                        )
                                    )
                                }
                            }
                        }
                        val messageRecords = database.rawQuery(
                            """
                            SELECT m.message_id, m.operation_id, m.conversation_id,
                                   m.sender_identity_ref, m.sender_device_id, m.created_at,
                                   m.client_created_at, m.sender_sequence, m.accepted_at,
                                   m.delivered_at, m.server_sequence, m.plaintext,
                                   m.encrypted_envelope, m.delivery_state, m.read_at,
                                   m.sender_is_local, m.encryption_mode, m.deleted_for_everyone
                            FROM messages m
                            JOIN conversations c ON c.conversation_id = m.conversation_id
                            WHERE c.local_account_id = ?
                              AND (c.peer_identity_id IS NULL OR c.peer_identity_id != ?)
                            ORDER BY m.client_created_at, m.sender_identity_ref,
                                     COALESCE(m.sender_device_id, ''), COALESCE(m.sender_sequence, 0),
                                     m.message_id
                            """.trimIndent(),
                            arrayOf(localAccountId, localIdentityId)
                        ).use { rows ->
                            buildList {
                                while (rows.moveToNext()) {
                                    add(
                                        HistorySnapshotMessage(
                                            messageId = rows.getString(0),
                                            operationId = rows.getString(1),
                                            conversationId = rows.getString(2),
                                            senderIdentityRef = rows.getString(3),
                                            senderDeviceId = if (rows.isNull(4)) null else rows.getString(4),
                                            createdAt = rows.getLong(5),
                                            clientCreatedAt = rows.getLong(6),
                                            senderSequence = if (rows.isNull(7)) null else rows.getLong(7),
                                            acceptedAt = if (rows.isNull(8)) null else rows.getLong(8),
                                            deliveredAt = if (rows.isNull(9)) null else rows.getLong(9),
                                            serverSequence = if (rows.isNull(10)) null else rows.getLong(10),
                                            plaintext = rows.getString(11),
                                            payloadBase64 = Base64.encodeToString(rows.getBlob(12), Base64.NO_WRAP),
                                            deliveryState = rows.getString(13),
                                            readAt = if (rows.isNull(14)) null else rows.getLong(14),
                                            isMine = rows.getInt(15) == 1,
                                            encryptionMode = rows.getString(16),
                                            deletedForEveryone = rows.getInt(17) == 1
                                        )
                                    )
                                }
                            }
                        }
                        database.setTransactionSuccessful()
                        return HistorySnapshot(
                            snapshotId = snapshotId,
                            localAccountId = localAccountId,
                            localIdentityId = localIdentityId,
                            snapshotCutoffCursor = cutoffCursor.toString(),
                            conversations = conversationRecords,
                            messages = messageRecords
                        )
                    } finally {
                        database.endTransaction()
                    }
                }

    fun historyMessageChangesAfter(
        localAccountId: String,
        cursor: Long,
        limit: Int = 100
    ): List<HistoryMessageChange> = requireDatabase().rawQuery(
        """
        SELECT cursor, operation_id, message_id, conversation_id, action
        FROM history_message_changes
        WHERE local_account_id = ? AND cursor > ?
        ORDER BY cursor
        LIMIT ?
        """.trimIndent(),
        arrayOf(localAccountId, cursor.toString(), limit.toString())
    ).use { rows ->
        buildList {
            while (rows.moveToNext()) {
                add(
                    HistoryMessageChange(
                        cursor = rows.getLong(0),
                        operationId = rows.getString(1),
                        messageId = rows.getString(2),
                        conversationId = rows.getString(3),
                        action = rows.getString(4)
                    )
                )
            }
        }
    }

    fun historyMessageForChange(
        change: HistoryMessageChange,
        localAccountId: String
    ): HistorySnapshotMessage? = requireDatabase().rawQuery(
        """
        SELECT m.message_id, m.operation_id, m.conversation_id,
               m.sender_identity_ref, m.sender_device_id, m.created_at,
               m.client_created_at, m.sender_sequence, m.accepted_at,
               m.delivered_at, m.server_sequence, m.plaintext,
               m.encrypted_envelope, m.delivery_state, m.read_at,
               m.sender_is_local, m.encryption_mode, m.deleted_for_everyone
        FROM messages m
        JOIN conversations c ON c.conversation_id = m.conversation_id
        WHERE m.message_id = ? AND c.local_account_id = ?
        LIMIT 1
        """.trimIndent(),
        arrayOf(change.messageId, localAccountId)
    ).use { rows ->
        if (!rows.moveToFirst()) null else HistorySnapshotMessage(
            messageId = rows.getString(0),
            operationId = rows.getString(1),
            conversationId = rows.getString(2),
            senderIdentityRef = rows.getString(3),
            senderDeviceId = if (rows.isNull(4)) null else rows.getString(4),
            createdAt = rows.getLong(5),
            clientCreatedAt = rows.getLong(6),
            senderSequence = if (rows.isNull(7)) null else rows.getLong(7),
            acceptedAt = if (rows.isNull(8)) null else rows.getLong(8),
            deliveredAt = if (rows.isNull(9)) null else rows.getLong(9),
            serverSequence = if (rows.isNull(10)) null else rows.getLong(10),
            plaintext = rows.getString(11),
            payloadBase64 = Base64.encodeToString(rows.getBlob(12), Base64.NO_WRAP),
            deliveryState = rows.getString(13),
            readAt = if (rows.isNull(14)) null else rows.getLong(14),
            isMine = rows.getInt(15) == 1,
            encryptionMode = rows.getString(16),
            deletedForEveryone = rows.getInt(17) == 1
        )
    }

    fun persistHistoryTransfer(
        transfer: LocalHistoryTransfer,
        blocks: List<LocalHistoryTransferBlock>
    ) {
        require(transfer.transferId.isNotBlank() && transfer.snapshotId.isNotBlank())
        require(transfer.totalBlocks in 1..32_768 && blocks.size == transfer.totalBlocks)
        require(blocks.map { it.index }.toSet().size == transfer.totalBlocks)
        val database = requireDatabase()
        database.beginTransaction()
        try {
            val existing = database.rawQuery(
                """
                SELECT server_origin, snapshot_id, snapshot_cutoff_cursor, total_blocks, snapshot_hash,
                       identity_id, sender_device_id, recipient_device_id, expires_at
                FROM history_transfer_sessions
                WHERE transfer_id = ? AND local_account_id = ?
                """.trimIndent(),
                arrayOf(transfer.transferId, transfer.localAccountId)
            ).use { rows ->
                if (!rows.moveToFirst()) null else listOf(
                    rows.getString(0),
                    rows.getString(1),
                    rows.getLong(2).toString(),
                    rows.getInt(3).toString(),
                    rows.getString(4),
                    rows.getString(5),
                    rows.getString(6),
                    rows.getString(7),
                    rows.getLong(8).toString()
                )
            }
            if (existing != null) {
                check(
                    existing == listOf(
        transfer.serverOrigin.trimEnd('/'),
        transfer.snapshotId,
        transfer.snapshotCutoffCursor.toString(),
        transfer.totalBlocks.toString(),
        transfer.snapshotHash,
        transfer.identityId,
        transfer.senderDeviceId,
        transfer.recipientDeviceId,
        transfer.expiresAt.toString()
                    )
                ) { "El ID de transferencia ya está asociado a otro snapshot." }
                val count = database.rawQuery(
                    "SELECT COUNT(*) FROM history_transfer_blocks WHERE transfer_id = ?",
                    arrayOf(transfer.transferId)
                ).use { rows -> if (rows.moveToFirst()) rows.getInt(0) else 0 }
                check(count == transfer.totalBlocks) { "El snapshot local está incompleto." }
                database.setTransactionSuccessful()
                return
            }
            val values = ContentValues().apply {
                put("transfer_id", transfer.transferId)
                put("local_account_id", transfer.localAccountId)
                put("server_origin", transfer.serverOrigin.trimEnd('/'))
                put("snapshot_id", transfer.snapshotId)
                put("snapshot_cutoff_cursor", transfer.snapshotCutoffCursor)
                put("total_blocks", transfer.totalBlocks)
                put("snapshot_hash", transfer.snapshotHash)
                put("identity_id", transfer.identityId)
                put("sender_device_id", transfer.senderDeviceId)
                put("recipient_device_id", transfer.recipientDeviceId)
                put("expires_at", transfer.expiresAt)
            }
            database.insertOrThrow("history_transfer_sessions", null, values)
            blocks.sortedBy { it.index }.forEach { block ->
                require(block.index in 0 until transfer.totalBlocks)
                require(block.payload.isNotEmpty() && block.payload.size <= 256 * 1024)
                require(HistoryTransferProtocol.sha256(block.payload) == block.blockHash)
                database.insertOrThrow(
                    "history_transfer_blocks",
                    null,
                    ContentValues().apply {
        put("transfer_id", transfer.transferId)
        put("block_index", block.index)
        put("block_hash", block.blockHash)
        put("payload", block.payload)
        put("acknowledged", if (block.acknowledged) 1 else 0)
                    }
                )
            }
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
    }

    fun historyTransfer(
        transferId: String,
        localAccountId: String
    ): LocalHistoryTransfer? = requireDatabase().rawQuery(
        """
        SELECT transfer_id, server_origin, snapshot_id, snapshot_cutoff_cursor, total_blocks, snapshot_hash,
               identity_id, sender_device_id, recipient_device_id, expires_at
        FROM history_transfer_sessions
        WHERE transfer_id = ? AND local_account_id = ?
        """.trimIndent(),
        arrayOf(transferId, localAccountId)
    ).use { rows ->
        if (!rows.moveToFirst()) null else LocalHistoryTransfer(
            transferId = rows.getString(0),
            localAccountId = localAccountId,
            serverOrigin = rows.getString(1),
            snapshotId = rows.getString(2),
            snapshotCutoffCursor = rows.getLong(3),
            totalBlocks = rows.getInt(4),
            snapshotHash = rows.getString(5),
            identityId = rows.getString(6),
            senderDeviceId = rows.getString(7),
            recipientDeviceId = rows.getString(8),
            expiresAt = rows.getLong(9)
        )
    }

    fun activeHistoryTransfers(localAccountId: String, now: Long = System.currentTimeMillis()): List<LocalHistoryTransfer> {
        cleanupExpiredHistoryTransfers(now)
        return requireDatabase().rawQuery(
            """
            SELECT transfer_id, server_origin, snapshot_id, snapshot_cutoff_cursor, total_blocks, snapshot_hash,
                   identity_id, sender_device_id, recipient_device_id, expires_at
            FROM history_transfer_sessions
            WHERE local_account_id = ? AND expires_at > ?
            ORDER BY expires_at
            """.trimIndent(),
            arrayOf(localAccountId, now.toString())
        ).use { rows ->
            buildList {
                while (rows.moveToNext()) {
                    add(
        LocalHistoryTransfer(
            transferId = rows.getString(0),
            serverOrigin = rows.getString(1),
            localAccountId = localAccountId,
            snapshotId = rows.getString(2),
            snapshotCutoffCursor = rows.getLong(3),
            totalBlocks = rows.getInt(4),
            snapshotHash = rows.getString(5),
            identityId = rows.getString(6),
            senderDeviceId = rows.getString(7),
            recipientDeviceId = rows.getString(8),
            expiresAt = rows.getLong(9)
        )
                    )
                }
            }
        }
    }

    fun historyTransferBlocks(transferId: String): List<LocalHistoryTransferBlock> =
        requireDatabase().rawQuery(
            """
            SELECT block_index, block_hash, payload, acknowledged
            FROM history_transfer_blocks
            WHERE transfer_id = ?
            ORDER BY block_index
            """.trimIndent(),
            arrayOf(transferId)
        ).use { rows ->
            buildList {
                while (rows.moveToNext()) {
                    add(
        LocalHistoryTransferBlock(
            index = rows.getInt(0),
            blockHash = rows.getString(1),
            payload = rows.getBlob(2),
            acknowledged = rows.getInt(3) == 1
        )
                    )
                }
            }
        }

    fun acknowledgeHistoryTransferBlock(
        transferId: String,
        index: Int,
        blockHash: String
    ): Boolean = requireDatabase().rawQuery(
        """
        SELECT 1 FROM history_transfer_blocks
        WHERE transfer_id = ? AND block_index = ? AND block_hash = ?
        """.trimIndent(),
        arrayOf(transferId, index.toString(), blockHash)
    ).use { rows ->
        if (!rows.moveToFirst()) false else {
            requireDatabase().execSQL(
                """
                UPDATE history_transfer_blocks SET acknowledged = 1
                WHERE transfer_id = ? AND block_index = ? AND block_hash = ?
                """.trimIndent(),
                arrayOf(transferId, index, blockHash)
            )
            true
        }
    }

    fun markHistoryTransferBlocksReceived(transferId: String, indexes: List<Int>) {
        val database = requireDatabase()
        database.beginTransaction()
        try {
            val total = database.rawQuery(
                "SELECT total_blocks FROM history_transfer_sessions WHERE transfer_id = ?",
                arrayOf(transferId)
            ).use { rows -> check(rows.moveToFirst()) { "La transferencia no existe." }; rows.getInt(0) }
            require(indexes.size <= total && indexes.toSet().size == indexes.size)
            indexes.forEach { index ->
                require(index in 0 until total)
                val updated = database.update(
                    "history_transfer_blocks",
                    ContentValues().apply { put("acknowledged", 1) },
                    "transfer_id = ? AND block_index = ?",
                    arrayOf(transferId, index.toString())
                )
                check(updated == 1) { "Web confirmó un bloque inexistente." }
            }
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
    }

    fun cleanupExpiredHistoryTransfers(now: Long = System.currentTimeMillis()) {
        val database = requireDatabase()
        val expired = database.rawQuery(
            "SELECT transfer_id FROM history_transfer_sessions WHERE expires_at <= ?",
            arrayOf(now.toString())
        ).use { rows -> buildList { while (rows.moveToNext()) add(rows.getString(0)) } }
        database.beginTransaction()
        try {
            expired.forEach { transferId ->
                database.delete("history_transfer_blocks", "transfer_id = ?", arrayOf(transferId))
                database.delete("history_transfer_sessions", "transfer_id = ?", arrayOf(transferId))
            }
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
    }

    fun removeHistoryTransfer(transferId: String) {
        val database = requireDatabase()
        database.beginTransaction()
        try {
            database.delete("history_transfer_blocks", "transfer_id = ?", arrayOf(transferId))
            database.delete("history_transfer_sessions", "transfer_id = ?", arrayOf(transferId))
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
    }

    fun webHistorySyncCursor(
        localAccountId: String,
        serverOrigin: String,
        webDeviceId: String
    ): Long = requireDatabase().rawQuery(
        """
        SELECT cursor FROM web_history_sync_cursors
        WHERE local_account_id = ? AND server_origin = ? AND web_device_id = ?
        """.trimIndent(),
        arrayOf(localAccountId, serverOrigin.trimEnd('/'), webDeviceId)
    ).use { rows -> if (rows.moveToFirst()) rows.getLong(0) else 0L }

    fun webHistorySyncDevices(
        localAccountId: String,
        serverOrigin: String
    ): List<String> = requireDatabase().rawQuery(
        """
        SELECT web_device_id FROM web_history_sync_cursors
        WHERE local_account_id = ? AND server_origin = ?
        ORDER BY web_device_id
        """.trimIndent(),
        arrayOf(localAccountId, serverOrigin.trimEnd('/'))
    ).use { rows -> buildList { while (rows.moveToNext()) add(rows.getString(0)) } }

    fun isWebHistoryOperationSynced(
        localAccountId: String,
        serverOrigin: String,
        webDeviceId: String,
        operationId: String
    ): Boolean = requireDatabase().rawQuery(
        """
        SELECT 1 FROM web_history_sync_operations
        WHERE local_account_id = ? AND server_origin = ? AND web_device_id = ?
          AND operation_id = ?
        """.trimIndent(),
        arrayOf(localAccountId, serverOrigin.trimEnd('/'), webDeviceId, operationId)
    ).use { it.moveToFirst() }

    fun markWebHistoryOperationSynced(
        localAccountId: String,
        serverOrigin: String,
        webDeviceId: String,
        operationId: String
    ) {
        requireDatabase().insertWithOnConflict(
            "web_history_sync_operations",
            null,
            ContentValues().apply {
                put("local_account_id", localAccountId)
                put("server_origin", serverOrigin.trimEnd('/'))
                put("web_device_id", webDeviceId)
                put("operation_id", operationId)
                put("changed_at", System.currentTimeMillis())
            },
            SQLiteDatabase.CONFLICT_IGNORE
        )
    }

    fun cleanupWebHistorySyncOperations(
        cutoff: Long = System.currentTimeMillis() - HISTORY_CHANGE_RETENTION_MILLIS
    ) {
        requireDatabase().delete(
            "web_history_sync_operations",
            "changed_at < ?",
            arrayOf(cutoff.toString())
        )
    }

    fun saveWebHistorySyncCursor(
        localAccountId: String,
        serverOrigin: String,
        webDeviceId: String,
        cursor: Long
    ) {
        val database = requireDatabase()
        database.execSQL(
            """
            INSERT INTO web_history_sync_cursors(
                local_account_id, server_origin, web_device_id, cursor
            ) VALUES(?, ?, ?, ?)
            ON CONFLICT(local_account_id, server_origin, web_device_id)
            DO UPDATE SET cursor = MAX(cursor, excluded.cursor)
            """.trimIndent(),
            arrayOf(localAccountId, serverOrigin.trimEnd('/'), webDeviceId, cursor)
        )
    }

    fun messages(
        conversationId: String,
        localAccountId: String? = null
    ): List<LocalMessage> {
        val accountFilter = if (localAccountId == null) {
            ""
        } else {
            """
            AND EXISTS (
                SELECT 1 FROM conversations c
                WHERE c.conversation_id = messages.conversation_id
                  AND c.local_account_id = ?
            )
            """.trimIndent()
        }
        val cursor = requireDatabase().rawQuery(
            """
            SELECT message_id, sender_identity_ref, sender_device_id, created_at,
                   client_created_at, sender_sequence, accepted_at, delivered_at,
                   server_sequence,
                   plaintext, delivery_state, read_at, sender_is_local, encryption_mode,
                   delivery_diagnostic, deleted_for_everyone
            FROM messages
            WHERE conversation_id = ?
            $accountFilter
            ORDER BY client_created_at, sender_identity_ref,
                     COALESCE(sender_device_id, ''), COALESCE(sender_sequence, 0),
                     message_id
            """.trimIndent(),
            if (localAccountId == null) arrayOf(conversationId)
            else arrayOf(conversationId, localAccountId)
        )
        val messages = cursor.use { rows ->
            buildList {
                while (rows.moveToNext()) {
                    add(
                        LocalMessage(
                            id = rows.getString(0),
                            senderIdentityRef = rows.getString(1),
                            senderDeviceId = if (rows.isNull(2)) null else rows.getString(2),
                            createdAt = rows.getLong(3),
                            clientCreatedAt = rows.getLong(4),
                            senderSequence = if (rows.isNull(5)) null else rows.getLong(5),
                            acceptedAt = if (rows.isNull(6)) null else rows.getLong(6),
                            deliveredAt = if (rows.isNull(7)) null else rows.getLong(7),
                            serverSequence = if (rows.isNull(8)) null else rows.getLong(8),
                            plaintext = rows.getString(9),
                            deliveryState = rows.getString(10),
                            readAt = if (rows.isNull(11)) null else rows.getLong(11),
                            isMine = rows.getInt(12) == 1,
                            encryptionMode = MessageEncryptionMode.fromDatabase(rows.getString(13)),
                            deliveryDiagnostic = if (rows.isNull(14)) null else rows.getString(14),
                            isDeletedForEveryone = rows.getInt(15) == 1
                        )
                    )
                }
            }
        }
        return messages.sortedByMessageOrder()
    }

    fun saveMissedCall(
        callId: String,
        conversationId: String,
        peerIdentityId: String,
        createdAt: Long,
        diagnostic: String
    ): Boolean {
        require(UUID.fromString(callId).toString() == callId) {
            "El identificador de llamada no es válido."
        }
        require(UUID.fromString(peerIdentityId).toString() == peerIdentityId) {
            "La identidad remota no es válida."
        }
        require(createdAt > 0) { "La fecha de la llamada no es válida." }
        require(diagnostic.isNotBlank()) { "El diagnóstico de llamada está vacío." }
        val database = requireDatabase()
        database.beginTransaction()
        try {
            val inserted = database.insertWithOnConflict(
                "call_logs",
                null,
                ContentValues().apply {
                    put("call_id", callId)
                    put("conversation_id", conversationId)
                    put("peer_identity_id", peerIdentityId)
                    put("created_at", createdAt)
                    put("diagnostic", diagnostic)
                },
                SQLiteDatabase.CONFLICT_IGNORE
            ) != -1L
            if (inserted) {
                database.execSQL(
                    """
                    UPDATE conversations
                    SET last_activity_at = MAX(last_activity_at, ?)
                    WHERE conversation_id = ?
                    """.trimIndent(),
                    arrayOf<Any>(createdAt, conversationId)
                )
            }
            database.setTransactionSuccessful()
            return inserted
        } finally {
            database.endTransaction()
        }
    }

    fun callLogs(
        conversationId: String,
        localAccountId: String? = null
    ): List<LocalCallLog> {
        val accountFilter = if (localAccountId == null) "" else """
            AND EXISTS (
                SELECT 1 FROM conversations c
                WHERE c.conversation_id = call_logs.conversation_id
                  AND c.local_account_id = ?
            )
        """.trimIndent()
        val arguments = if (localAccountId == null) {
            arrayOf(conversationId)
        } else {
            arrayOf(conversationId, localAccountId)
        }
        return requireDatabase().rawQuery(
            """
            SELECT call_id, conversation_id, peer_identity_id, created_at, diagnostic
            FROM call_logs
            WHERE conversation_id = ?
            $accountFilter
            ORDER BY created_at, call_id
            """.trimIndent(),
            arguments
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(
                        LocalCallLog(
                            callId = cursor.getString(0),
                            conversationId = cursor.getString(1),
                            peerIdentityId = cursor.getString(2),
                            createdAt = cursor.getLong(3),
                            diagnostic = cursor.getString(4)
                        )
                    )
                }
            }
        }
    }

    fun imageAttachment(messageId: String): ByteArray? {
        val payload = requireDatabase().rawQuery(
            "SELECT encrypted_envelope FROM messages WHERE message_id = ?",
            arrayOf(messageId)
        ).use { cursor ->
            if (cursor.moveToFirst()) cursor.getBlob(0) else null
        } ?: return null
        return ChatMessagePayload.imageBytes(payload)
    }

    fun imageAttachments(
        conversationId: String,
        localAccountId: String
    ): List<StoredImageAttachment> =
        messages(conversationId, localAccountId).mapNotNull { message ->
            if (message.plaintext != ChatMessagePayload.IMAGE_PLACEHOLDER) {
                return@mapNotNull null
            }
            val image = imageAttachment(message.id) ?: return@mapNotNull null
            StoredImageAttachment(message, image.size.toLong())
        }

    fun deleteImageMessages(
        conversationId: String,
        messageIds: List<String>,
        localAccountId: String
    ) {
        require(messageIds.isNotEmpty()) { "Selecciona al menos una imagen." }
        require(messageIds.size == messageIds.toSet().size) {
            "La selección contiene imágenes duplicadas."
        }
        val database = requireDatabase()
        database.beginTransaction()
        try {
            messageIds.forEach { messageId ->
                val payload = database.rawQuery(
                    """
                    SELECT m.encrypted_envelope
                    FROM messages m
                    JOIN conversations c ON c.conversation_id = m.conversation_id
                    WHERE m.message_id = ?
                      AND m.conversation_id = ?
                      AND c.local_account_id = ?
                      AND m.plaintext = ?
                    """.trimIndent(),
                    arrayOf(
                        messageId,
                        conversationId,
                        localAccountId,
                        ChatMessagePayload.IMAGE_PLACEHOLDER
                    )
                ).use { cursor ->
                    if (cursor.moveToFirst()) cursor.getBlob(0) else null
                }
                check(payload?.let { ChatMessagePayload.imageBytes(it) } != null) {
                    "La imagen seleccionada ya no existe en este chat."
                }
                database.delete("pending_packets", "message_id = ?", arrayOf(messageId))
                check(
                    database.delete(
                        "messages",
                        "message_id = ? AND conversation_id = ?",
                        arrayOf(messageId, conversationId)
                    ) == 1
                ) { "No se pudo eliminar la imagen seleccionada." }
            }
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
    }

    fun pendingPackets(): List<PendingPacket> {
        val cursor = requireDatabase().rawQuery(
            """
            SELECT p.message_id, m.operation_id, m.conversation_id, p.route_server_origin,
                   p.encrypted_envelope, p.created_at, m.sender_sequence,
                   c.peer_identity_id,
                   c.peer_device_id, c.peer_remote_user_id
            FROM pending_packets p
            JOIN messages m ON m.message_id = p.message_id
            JOIN conversations c ON c.conversation_id = m.conversation_id
            ORDER BY p.created_at
            """.trimIndent(),
            null
        )
        return cursor.use { rows ->
            buildList {
                while (rows.moveToNext()) {
                    add(
                        PendingPacket(
                            messageId = rows.getString(0),
                            operationId = rows.getString(1),
                            conversationId = rows.getString(2),
                            routeServerOrigin = rows.getString(3),
                            encryptedEnvelope = rows.getBlob(4),
                            createdAt = rows.getLong(5),
                            senderSequence = if (rows.isNull(6)) null else rows.getLong(6),
                            recipientIdentityId = if (rows.isNull(7)) null else rows.getString(7),
                            recipientDeviceId = if (rows.isNull(8)) null else rows.getString(8),
                            remoteUserId = if (rows.isNull(9)) null else rows.getString(9)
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
                    addLocalAccountId(database)
                    createIdentityKeyTables(database)
                    createRecoveryStateTable(database)
                    addMessagePersistenceColumns(database)
                    addMessageOrderingColumns(database)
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
                    addLocalAccountId(database)
                    createIdentityKeyTables(database)
                    createRecoveryStateTable(database)
                    addMessagePersistenceColumns(database)
                    addMessageOrderingColumns(database)
                    database.version = DATABASE_VERSION
                    database.setTransactionSuccessful()
                } finally {
                    database.endTransaction()
                }
            }
            3 -> {
                database.beginTransaction()
                try {
                    addLocalAccountId(database)
                    createIdentityKeyTables(database)
                    createRecoveryStateTable(database)
                    addMessagePersistenceColumns(database)
                    addMessageOrderingColumns(database)
                    database.version = DATABASE_VERSION
                    database.setTransactionSuccessful()
                } finally {
                    database.endTransaction()
                }
            }
            4 -> {
                database.beginTransaction()
                try {
                    createIdentityKeyTables(database)
                    createRecoveryStateTable(database)
                    addMessagePersistenceColumns(database)
                    addMessageOrderingColumns(database)
                    database.version = DATABASE_VERSION
                    database.setTransactionSuccessful()
                } finally {
                    database.endTransaction()
                }
            }
            5 -> {
                database.beginTransaction()
                try {
                    createRecoveryStateTable(database)
                    addMessagePersistenceColumns(database)
                    addMessageOrderingColumns(database)
                    database.version = DATABASE_VERSION
                    database.setTransactionSuccessful()
                } finally {
                    database.endTransaction()
                }
            }
            6 -> {
                database.beginTransaction()
                try {
                    database.execSQL("ALTER TABLE conversations ADD COLUMN peer_identity_id TEXT")
                    database.execSQL("ALTER TABLE conversations ADD COLUMN peer_device_id TEXT")
                    database.execSQL("ALTER TABLE messages ADD COLUMN read_at INTEGER")
                    database.execSQL("ALTER TABLE messages ADD COLUMN sender_device_id TEXT")
                    addMessagePersistenceColumns(database)
                    addMessageOrderingColumns(database)
                    database.version = DATABASE_VERSION
                    database.setTransactionSuccessful()
                } finally {
                    database.endTransaction()
                }
            }
            7 -> {
                database.beginTransaction()
                try {
                    createStandaloneDeviceKeyTable(database)
                    addMessagePersistenceColumns(database)
                    addMessageOrderingColumns(database)
                    database.version = DATABASE_VERSION
                    database.setTransactionSuccessful()
                } finally {
                    database.endTransaction()
                }
            }
            8 -> {
                database.beginTransaction()
                try {
                    addMessagePersistenceColumns(database)
                    addMessageOrderingColumns(database)
                    database.version = DATABASE_VERSION
                    database.setTransactionSuccessful()
                } finally {
                    database.endTransaction()
                }
            }
            9 -> {
                database.beginTransaction()
                try {
                    addMessageOrderingColumns(database)
                    database.version = DATABASE_VERSION
                    database.setTransactionSuccessful()
                } finally {
                    database.endTransaction()
                }
            }
            10 -> {
                database.beginTransaction()
                try {
                    createContactProfiles(database)
                    addContactProfileUsernameUpdatedAt(database)
                    database.version = DATABASE_VERSION
                    database.setTransactionSuccessful()
                } finally {
                    database.endTransaction()
                }
            }
            11 -> {
                database.beginTransaction()
                try {
                    database.version = DATABASE_VERSION
                    database.setTransactionSuccessful()
                } finally {
                    database.endTransaction()
                }
            }
            12 -> {
                database.beginTransaction()
                try {
                    createStickerTables(database)
                    database.version = DATABASE_VERSION
                    database.setTransactionSuccessful()
                } finally {
                    database.endTransaction()
                }
            }
            13 -> {
                database.beginTransaction()
                try {
                    createGifTables(database)
                    database.version = DATABASE_VERSION
                    database.setTransactionSuccessful()
                } finally {
                    database.endTransaction()
                }
            }
            14, 15 -> {
                database.beginTransaction()
                try {
                    addMessageDeletionColumns(database)
                    createFileTransferTables(database)
                    database.version = DATABASE_VERSION
                    database.setTransactionSuccessful()
                } finally {
                    database.endTransaction()
                }
            }
            16 -> {
                database.beginTransaction()
                try {
                    addMessageDeletionColumns(database)
                    createFileTransferTables(database)
                    database.version = DATABASE_VERSION
                    database.setTransactionSuccessful()
                } finally {
                    database.endTransaction()
                }
            }
            17 -> {
                database.beginTransaction()
                try {
                    createFileTransferTables(database)
                    database.version = DATABASE_VERSION
                    database.setTransactionSuccessful()
                } finally {
                    database.endTransaction()
                }
            }
            18 -> {
                database.beginTransaction()
                try {
                    createCallAccessRules(database)
                    database.version = DATABASE_VERSION
                    database.setTransactionSuccessful()
                } finally {
                    database.endTransaction()
                }
            }
            19 -> {
                database.beginTransaction()
                try {
                    addMessageOperationId(database)
                    database.version = DATABASE_VERSION
                    database.setTransactionSuccessful()
                } finally {
                    database.endTransaction()
                }
            }
            20 -> {
                database.beginTransaction()
                try {
                    createHistoryMessageChangeLog(database)
                    database.version = DATABASE_VERSION
                    database.setTransactionSuccessful()
                } finally {
                    database.endTransaction()
                }
            }
            21 -> {
                database.beginTransaction()
                try {
                    createHistoryTransferTables(database)
                    database.version = DATABASE_VERSION
                    database.setTransactionSuccessful()
                } finally {
                    database.endTransaction()
                }
            }
            22 -> {
                database.beginTransaction()
                try {
                    createCallLogs(database)
                    database.version = DATABASE_VERSION
                    database.setTransactionSuccessful()
                } finally {
                    database.endTransaction()
                }
            }
            23 -> {
                database.beginTransaction()
                try {
                    database.version = DATABASE_VERSION
                    database.setTransactionSuccessful()
                } finally {
                    database.endTransaction()
                }
            }
            24 -> {
                database.beginTransaction()
                try {
                    createContactProfiles(database)
                    addContactProfileUsernameUpdatedAt(database)
                    database.version = DATABASE_VERSION
                    database.setTransactionSuccessful()
                } finally {
                    database.endTransaction()
                }
            }
            DATABASE_VERSION -> Unit
            else -> throw IllegalStateException("La base local requiere una migración compatible.")
        }
        createStickerTables(database)
        createGifTables(database)
        createProfilePhotoReferences(database)
        createProfileAvatarTables(database)
        addMessageDeletionColumns(database)
        addMessageOperationId(database)
        createFileTransferTables(database)
        createCallAccessRules(database)
        createHistoryMessageChangeLog(database)
        createHistoryTransferTables(database)
        createCallLogs(database)
        createContactProfiles(database)
        addContactProfileUsernameUpdatedAt(database)
    }

    private fun createContactProfiles(database: SQLiteDatabase) {
        database.execSQL(
            """
            CREATE TABLE IF NOT EXISTS contact_profiles (
                local_account_id TEXT NOT NULL,
                server_origin TEXT NOT NULL REFERENCES servers(server_origin) ON DELETE CASCADE,
                remote_user_id TEXT NOT NULL,
                username TEXT NOT NULL DEFAULT '',
                email TEXT NOT NULL DEFAULT '',
                local_name TEXT,
                username_updated_at INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY(local_account_id, server_origin, remote_user_id)
            )
            """.trimIndent()
        )
    }

    private fun addContactProfileUsernameUpdatedAt(database: SQLiteDatabase) {
        val columns = database.rawQuery("PRAGMA table_info(contact_profiles)", null).use { cursor ->
            buildSet {
                while (cursor.moveToNext()) add(cursor.getString(1))
            }
        }
        if ("username_updated_at" !in columns) {
            database.execSQL(
                "ALTER TABLE contact_profiles ADD COLUMN username_updated_at INTEGER NOT NULL DEFAULT 0"
            )
        }
    }

    private fun createCallLogs(database: SQLiteDatabase) {
        database.execSQL(
            """
            CREATE TABLE IF NOT EXISTS call_logs (
                call_id TEXT NOT NULL,
                conversation_id TEXT NOT NULL
                    REFERENCES conversations(conversation_id) ON DELETE CASCADE,
                peer_identity_id TEXT NOT NULL,
                created_at INTEGER NOT NULL,
                diagnostic TEXT NOT NULL,
                PRIMARY KEY (conversation_id, call_id)
            )
            """.trimIndent()
        )
        database.execSQL(
            """
            CREATE INDEX IF NOT EXISTS call_logs_conversation_time
            ON call_logs(conversation_id, created_at)
            """.trimIndent()
        )
    }

    private fun createHistoryMessageChangeLog(database: SQLiteDatabase) {
        database.execSQL(
            """
            CREATE TABLE IF NOT EXISTS history_message_changes (
                cursor INTEGER PRIMARY KEY AUTOINCREMENT,
                operation_id TEXT NOT NULL,
                message_id TEXT NOT NULL,
                conversation_id TEXT NOT NULL,
                local_account_id TEXT NOT NULL,
                action TEXT NOT NULL CHECK(action IN ('UPSERT', 'DELETE')),
                changed_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        database.execSQL(
            "CREATE INDEX IF NOT EXISTS history_message_changes_account_cursor " +
                "ON history_message_changes(local_account_id, cursor)"
        )
        database.execSQL(
            """
            CREATE TRIGGER IF NOT EXISTS history_messages_after_insert
            AFTER INSERT ON messages
            BEGIN
                INSERT INTO history_message_changes(
                    operation_id, message_id, conversation_id, local_account_id, action, changed_at
                )
                SELECT NEW.operation_id, NEW.message_id, NEW.conversation_id,
                       c.local_account_id, 'UPSERT',
                       CAST(strftime('%s', 'now') AS INTEGER) * 1000
                FROM conversations c
                WHERE c.conversation_id = NEW.conversation_id;
            END
            """.trimIndent()
        )
        database.execSQL(
            """
            CREATE TRIGGER IF NOT EXISTS history_messages_after_update
            AFTER UPDATE ON messages
            BEGIN
                INSERT INTO history_message_changes(
                    operation_id, message_id, conversation_id, local_account_id, action, changed_at
                )
                SELECT NEW.operation_id, NEW.message_id, NEW.conversation_id,
                       c.local_account_id, 'UPSERT',
                       CAST(strftime('%s', 'now') AS INTEGER) * 1000
                FROM conversations c
                WHERE c.conversation_id = NEW.conversation_id;
            END
            """.trimIndent()
        )
        database.execSQL(
            """
            CREATE TRIGGER IF NOT EXISTS history_messages_after_delete
            AFTER DELETE ON messages
            BEGIN
                INSERT INTO history_message_changes(
                    operation_id, message_id, conversation_id, local_account_id, action, changed_at
                )
                SELECT OLD.operation_id, OLD.message_id, OLD.conversation_id,
                       c.local_account_id, 'DELETE',
                       CAST(strftime('%s', 'now') AS INTEGER) * 1000
                FROM conversations c
                WHERE c.conversation_id = OLD.conversation_id;
            END
            """.trimIndent()
        )
    }

    private fun createHistoryTransferTables(database: SQLiteDatabase) {
        database.execSQL(
            """
            CREATE TABLE IF NOT EXISTS history_transfer_sessions (
                transfer_id TEXT PRIMARY KEY NOT NULL,
                local_account_id TEXT NOT NULL,
                server_origin TEXT NOT NULL,
                snapshot_id TEXT NOT NULL,
                snapshot_cutoff_cursor INTEGER NOT NULL,
                total_blocks INTEGER NOT NULL,
                snapshot_hash TEXT NOT NULL,
                identity_id TEXT NOT NULL,
                sender_device_id TEXT NOT NULL,
                recipient_device_id TEXT NOT NULL,
                expires_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        database.execSQL(
            "CREATE INDEX IF NOT EXISTS history_transfer_sessions_account_expiry " +
                "ON history_transfer_sessions(local_account_id, expires_at)"
        )
        database.execSQL(
            """
            CREATE TABLE IF NOT EXISTS history_transfer_blocks (
                transfer_id TEXT NOT NULL,
                block_index INTEGER NOT NULL,
                block_hash TEXT NOT NULL,
                payload BLOB NOT NULL,
                acknowledged INTEGER NOT NULL DEFAULT 0 CHECK(acknowledged IN (0, 1)),
                PRIMARY KEY(transfer_id, block_index)
            )
            """.trimIndent()
        )
        database.execSQL(
            """
            CREATE TABLE IF NOT EXISTS web_history_sync_cursors (
                local_account_id TEXT NOT NULL,
                server_origin TEXT NOT NULL,
                web_device_id TEXT NOT NULL,
                cursor INTEGER NOT NULL,
                PRIMARY KEY(local_account_id, server_origin, web_device_id)
            )
            """.trimIndent()
        )
        database.execSQL(
            """
            CREATE TABLE IF NOT EXISTS web_history_sync_operations (
                local_account_id TEXT NOT NULL,
                server_origin TEXT NOT NULL,
                web_device_id TEXT NOT NULL,
                operation_id TEXT NOT NULL,
                changed_at INTEGER NOT NULL,
                PRIMARY KEY(local_account_id, server_origin, web_device_id, operation_id)
            )
            """.trimIndent()
        )
    }

    private fun createCallAccessRules(database: SQLiteDatabase) {
        database.execSQL(
            """
            CREATE TABLE IF NOT EXISTS call_access_rules (
                server_origin TEXT NOT NULL
                    REFERENCES servers(server_origin) ON DELETE CASCADE,
                local_account_id TEXT NOT NULL,
                owner_identity_id TEXT NOT NULL,
                peer_identity_id TEXT NOT NULL,
                allowed INTEGER NOT NULL DEFAULT 0 CHECK (allowed IN (0, 1)),
                blocked INTEGER NOT NULL DEFAULT 0 CHECK (blocked IN (0, 1)),
                updated_at INTEGER NOT NULL,
                PRIMARY KEY (
                    server_origin,
                    local_account_id,
                    owner_identity_id,
                    peer_identity_id
                ),
                CHECK (owner_identity_id <> peer_identity_id),
                CHECK (NOT (allowed = 1 AND blocked = 1))
            )
            """.trimIndent()
        )
    }

    private fun addMessageDeletionColumns(database: SQLiteDatabase) {
        val columns = database.rawQuery("PRAGMA table_info(messages)", null).use { cursor ->
            buildSet {
                while (cursor.moveToNext()) add(cursor.getString(1))
            }
        }
        if ("deleted_for_everyone" !in columns) {
            database.execSQL(
                "ALTER TABLE messages ADD COLUMN deleted_for_everyone INTEGER NOT NULL DEFAULT 0"
            )
        }
        database.execSQL(
            """
            CREATE TABLE IF NOT EXISTS remote_message_deletions (
                message_id TEXT PRIMARY KEY NOT NULL,
                sender_identity_id TEXT NOT NULL,
                client_created_at INTEGER NOT NULL,
                deleted_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        migrateRemoteMessageDeletionEventId(database)
    }

    private fun createStickerTables(database: SQLiteDatabase) {
        database.execSQL(
            """
            CREATE TABLE IF NOT EXISTS sticker_packs (
                pack_id TEXT PRIMARY KEY NOT NULL,
                route_server_origin TEXT NOT NULL REFERENCES servers(server_origin) ON DELETE CASCADE,
                local_account_id TEXT NOT NULL,
                name TEXT NOT NULL,
                created_at INTEGER NOT NULL,
                UNIQUE(route_server_origin, local_account_id, name)
            )
            """.trimIndent()
        )
        database.execSQL(
            """
            CREATE TABLE IF NOT EXISTS sticker_assets (
                sticker_id TEXT PRIMARY KEY NOT NULL,
                pack_id TEXT NOT NULL REFERENCES sticker_packs(pack_id) ON DELETE CASCADE,
                file_path TEXT NOT NULL,
                format TEXT NOT NULL CHECK(format IN ('PNG', 'WEBP')),
                width INTEGER NOT NULL CHECK(width BETWEEN 1 AND 512),
                height INTEGER NOT NULL CHECK(height BETWEEN 1 AND 512),
                sha256 TEXT NOT NULL,
                size_bytes INTEGER NOT NULL CHECK(size_bytes > 0),
                created_at INTEGER NOT NULL,
                sort_order INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        database.execSQL(
            """
            CREATE INDEX IF NOT EXISTS sticker_assets_pack_order
            ON sticker_assets(pack_id, sort_order, created_at)
            """.trimIndent()
        )
        database.execSQL(
            """
            CREATE TABLE IF NOT EXISTS message_sticker_attachments (
                message_id TEXT PRIMARY KEY NOT NULL
                    REFERENCES messages(message_id) ON DELETE CASCADE,
                route_server_origin TEXT NOT NULL REFERENCES servers(server_origin) ON DELETE CASCADE,
                local_account_id TEXT NOT NULL,
                file_path TEXT NOT NULL,
                format TEXT NOT NULL CHECK(format IN ('PNG', 'WEBP')),
                width INTEGER NOT NULL CHECK(width BETWEEN 1 AND 512),
                height INTEGER NOT NULL CHECK(height BETWEEN 1 AND 512),
                sha256 TEXT NOT NULL,
                size_bytes INTEGER NOT NULL CHECK(size_bytes > 0),
                sticker_id TEXT
            )
            """.trimIndent()
        )
    }

    private fun createGifTables(database: SQLiteDatabase) {
        database.execSQL(
            """
            CREATE TABLE IF NOT EXISTS gif_assets (
                gif_id TEXT PRIMARY KEY NOT NULL,
                route_server_origin TEXT NOT NULL REFERENCES servers(server_origin) ON DELETE CASCADE,
                local_account_id TEXT NOT NULL,
                file_path TEXT NOT NULL,
                width INTEGER NOT NULL CHECK(width BETWEEN 1 AND 1280),
                height INTEGER NOT NULL CHECK(height BETWEEN 1 AND 1280),
                sha256 TEXT NOT NULL,
                size_bytes INTEGER NOT NULL CHECK(size_bytes > 0),
                created_at INTEGER NOT NULL,
                CHECK(width * height <= 1228800),
                UNIQUE(route_server_origin, local_account_id, file_path)
            )
            """.trimIndent()
        )
        database.execSQL(
            """
            CREATE INDEX IF NOT EXISTS gif_assets_scope_order
            ON gif_assets(route_server_origin, local_account_id, created_at)
            """.trimIndent()
        )
        database.execSQL(
            """
            CREATE TABLE IF NOT EXISTS message_gif_attachments (
                message_id TEXT PRIMARY KEY NOT NULL
                    REFERENCES messages(message_id) ON DELETE CASCADE,
                route_server_origin TEXT NOT NULL REFERENCES servers(server_origin) ON DELETE CASCADE,
                local_account_id TEXT NOT NULL,
                file_path TEXT NOT NULL,
                width INTEGER NOT NULL CHECK(width BETWEEN 1 AND 1280),
                height INTEGER NOT NULL CHECK(height BETWEEN 1 AND 1280),
                sha256 TEXT NOT NULL,
                size_bytes INTEGER NOT NULL CHECK(size_bytes > 0),
                gif_id TEXT,
                CHECK(width * height <= 1228800)
            )
            """.trimIndent()
        )
    }

    private fun createFileTransferTables(database: SQLiteDatabase) {
        val conversationColumns = database.rawQuery(
            "PRAGMA table_info(conversations)",
            null
        ).use { cursor -> buildSet { while (cursor.moveToNext()) add(cursor.getString(1)) } }
        if ("video_compression_mode" !in conversationColumns) {
            database.execSQL(
                "ALTER TABLE conversations ADD COLUMN video_compression_mode TEXT NOT NULL DEFAULT 'ORIGINAL'"
            )
        }
        if ("audio_transfer_mode" !in conversationColumns) {
            database.execSQL(
                "ALTER TABLE conversations ADD COLUMN audio_transfer_mode TEXT NOT NULL DEFAULT 'ORIGINAL'"
            )
        }
        database.execSQL(
            """
            CREATE TABLE IF NOT EXISTS file_transfers (
                transfer_id TEXT NOT NULL,
                route_server_origin TEXT NOT NULL,
                local_account_id TEXT NOT NULL,
                conversation_id TEXT NOT NULL,
                remote_identity_id TEXT NOT NULL,
                remote_device_id TEXT NOT NULL,
                file_name TEXT NOT NULL,
                mime_type TEXT NOT NULL,
                file_size INTEGER NOT NULL,
                total_chunks INTEGER NOT NULL,
                chunk_size INTEGER NOT NULL,
                file_sha256 TEXT NOT NULL,
                direction TEXT NOT NULL CHECK(direction IN ('SEND', 'RECEIVE')),
                state TEXT NOT NULL,
                private_path TEXT NOT NULL,
                audio_path TEXT,
                audio_file_size INTEGER,
                audio_duration_ms INTEGER,
                audio_bitrate INTEGER,
                audio_sample_rate INTEGER,
                audio_channel_count INTEGER,
                audio_file_sha256 TEXT,
                audio_is_zip INTEGER NOT NULL DEFAULT 0,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                PRIMARY KEY(transfer_id, route_server_origin, local_account_id),
                UNIQUE(transfer_id)
            )
            """.trimIndent()
        )
        val transferColumns = database.rawQuery(
            "PRAGMA table_info(file_transfers)",
            null
        ).use { cursor -> buildSet { while (cursor.moveToNext()) add(cursor.getString(1)) } }
        listOf(
            "audio_path" to "TEXT",
            "audio_file_size" to "INTEGER",
            "audio_duration_ms" to "INTEGER",
            "audio_bitrate" to "INTEGER",
            "audio_sample_rate" to "INTEGER",
            "audio_channel_count" to "INTEGER",
            "audio_file_sha256" to "TEXT",
            "audio_is_zip" to "INTEGER NOT NULL DEFAULT 0"
        ).forEach { (name, type) ->
            if (name !in transferColumns) {
                database.execSQL("ALTER TABLE file_transfers ADD COLUMN $name $type")
            }
        }
        database.execSQL(
            """
            CREATE TABLE IF NOT EXISTS file_transfer_chunks (
                transfer_id TEXT NOT NULL REFERENCES file_transfers(transfer_id) ON DELETE CASCADE,
                chunk_index INTEGER NOT NULL,
                chunk_sha256 TEXT NOT NULL,
                PRIMARY KEY(transfer_id, chunk_index)
            )
            """.trimIndent()
        )
        database.execSQL(
            """
            CREATE INDEX IF NOT EXISTS file_transfers_conversation
            ON file_transfers(route_server_origin, local_account_id, conversation_id, created_at)
            """.trimIndent()
        )
    }

    private fun createProfilePhotoReferences(database: SQLiteDatabase) {
        database.execSQL(
            """
            CREATE TABLE IF NOT EXISTS local_profile_photos (
                server_origin TEXT NOT NULL REFERENCES servers(server_origin) ON DELETE CASCADE,
                remote_user_id TEXT NOT NULL,
                image_path TEXT NOT NULL,
                PRIMARY KEY(server_origin, remote_user_id)
            )
            """.trimIndent()
        )
        database.execSQL(
            """
            CREATE TABLE IF NOT EXISTS local_profile_photo_preferences (
                server_origin TEXT NOT NULL REFERENCES servers(server_origin) ON DELETE CASCADE,
                remote_user_id TEXT NOT NULL,
                selected_source TEXT NOT NULL CHECK(selected_source IN ('GOOGLE', 'CUSTOM')),
                google_avatar_url TEXT,
                PRIMARY KEY(server_origin, remote_user_id)
            )
            """.trimIndent()
        )
    }

    private fun createProfileAvatarTables(database: SQLiteDatabase) {
        database.execSQL(
            """
            CREATE TABLE IF NOT EXISTS profile_avatar_metadata (
                identity_ref TEXT NOT NULL,
                state_type TEXT NOT NULL CHECK(state_type IN ('POLICY', 'MANIFEST')),
                version INTEGER NOT NULL CHECK(version > 0),
                state_hash TEXT NOT NULL,
                payload_json TEXT NOT NULL,
                signature TEXT NOT NULL,
                updated_at INTEGER NOT NULL,
                PRIMARY KEY(identity_ref, state_type)
            )
            """.trimIndent()
        )
        database.execSQL(
            """
            CREATE TABLE IF NOT EXISTS profile_avatar_contacts (
                owner_identity_ref TEXT NOT NULL,
                contact_identity_ref TEXT NOT NULL,
                server_origin TEXT NOT NULL REFERENCES servers(server_origin) ON DELETE CASCADE,
                remote_user_id TEXT NOT NULL,
                display_name TEXT NOT NULL,
                allowed INTEGER NOT NULL DEFAULT 0 CHECK(allowed IN (0, 1)),
                PRIMARY KEY(owner_identity_ref, contact_identity_ref, server_origin)
            )
            """.trimIndent()
        )
        database.execSQL(
            """
            CREATE TABLE IF NOT EXISTS profile_avatar_sharing_settings (
                local_account_id TEXT NOT NULL,
                owner_identity_ref TEXT NOT NULL,
                enabled INTEGER NOT NULL DEFAULT 0 CHECK(enabled IN (0, 1)),
                privacy_mode TEXT NOT NULL DEFAULT 'TLS_ONLY'
                    CHECK(privacy_mode IN ('TLS_ONLY')),
                PRIMARY KEY(local_account_id, owner_identity_ref)
            )
            """.trimIndent()
        )
    }

    private fun createIdentityKeyTables(database: SQLiteDatabase) {
        database.execSQL(
            """
            CREATE TABLE local_identity_keys (
                identity_ref TEXT PRIMARY KEY NOT NULL,
                identity_key_id TEXT NOT NULL UNIQUE,
                public_key BLOB NOT NULL CHECK(length(public_key) = 32),
                private_seed BLOB NOT NULL CHECK(length(private_seed) = 32),
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        database.execSQL(
            """
            CREATE TABLE local_device_keys (
                device_key_id TEXT PRIMARY KEY NOT NULL,
                identity_ref TEXT NOT NULL REFERENCES local_identity_keys(identity_ref) ON DELETE CASCADE,
                server_origin TEXT NOT NULL REFERENCES servers(server_origin) ON DELETE CASCADE,
                remote_user_id TEXT NOT NULL,
                public_key BLOB NOT NULL CHECK(length(public_key) = 32),
                private_seed BLOB NOT NULL CHECK(length(private_seed) = 32),
                device_id TEXT,
                status TEXT NOT NULL CHECK(status IN ('PENDING', 'ACTIVE', 'REVOKED')),
                created_at INTEGER NOT NULL,
                UNIQUE(identity_ref, server_origin, remote_user_id, device_key_id)
            )
            """.trimIndent()
        )
        database.execSQL(
            "CREATE INDEX local_device_keys_account_status " +
                "ON local_device_keys(server_origin, remote_user_id, identity_ref, status)"
        )
    }

    private fun createRecoveryStateTable(database: SQLiteDatabase) {
        database.execSQL(
            """
            CREATE TABLE identity_recovery_state (
                server_origin TEXT NOT NULL REFERENCES servers(server_origin) ON DELETE CASCADE,
                remote_user_id TEXT NOT NULL,
                identity_ref TEXT NOT NULL,
                status TEXT NOT NULL CHECK(
                    status IN ('UNCONFIGURED', 'PENDING', 'REGISTERED', 'REVOKED', 'ERROR')
                ),
                key_id TEXT,
                protocol_version INTEGER,
                configured_at INTEGER,
                updated_at INTEGER NOT NULL,
                PRIMARY KEY(server_origin, remote_user_id, identity_ref)
            )
            """.trimIndent()
        )
    }

    private fun createStandaloneDeviceKeyTable(database: SQLiteDatabase) {
        database.execSQL(
            """
            CREATE TABLE standalone_device_keys (
                device_key_id TEXT PRIMARY KEY NOT NULL,
                identity_ref TEXT NOT NULL,
                server_origin TEXT NOT NULL REFERENCES servers(server_origin) ON DELETE CASCADE,
                remote_user_id TEXT NOT NULL,
                public_key BLOB NOT NULL CHECK(length(public_key) = 32),
                private_seed BLOB NOT NULL CHECK(length(private_seed) = 32),
                device_id TEXT,
                status TEXT NOT NULL CHECK(status IN ('PENDING', 'ACTIVE', 'REVOKED')),
                created_at INTEGER NOT NULL,
                UNIQUE(identity_ref, server_origin, remote_user_id, device_key_id)
            )
            """.trimIndent()
        )
    }

    private fun addMessagePersistenceColumns(database: SQLiteDatabase) {
        database.execSQL(
            "ALTER TABLE conversations ADD COLUMN persistence_mode TEXT NOT NULL DEFAULT 'NONE' " +
                "CHECK(persistence_mode IN ('NONE', 'RUST_RAM', 'POSTGRESQL'))"
        )
        database.execSQL("ALTER TABLE messages ADD COLUMN delivery_diagnostic TEXT")
    }

    private fun addMessageOrderingColumns(database: SQLiteDatabase) {
        database.execSQL(
            "ALTER TABLE messages ADD COLUMN client_created_at INTEGER NOT NULL DEFAULT 0"
        )
        database.execSQL(
            "UPDATE messages SET client_created_at = created_at WHERE client_created_at = 0"
        )
        database.execSQL("ALTER TABLE messages ADD COLUMN sender_sequence INTEGER")
        database.execSQL("ALTER TABLE messages ADD COLUMN accepted_at INTEGER")
        database.execSQL("ALTER TABLE messages ADD COLUMN delivered_at INTEGER")
        database.execSQL("ALTER TABLE messages ADD COLUMN server_sequence INTEGER")
        database.execSQL(
            """
            CREATE TABLE message_sequences (
                conversation_id TEXT NOT NULL REFERENCES conversations(conversation_id) ON DELETE CASCADE,
                sender_device_id TEXT NOT NULL,
                next_sequence INTEGER NOT NULL,
                PRIMARY KEY(conversation_id, sender_device_id)
            )
            """.trimIndent()
        )
        database.execSQL(
            "CREATE INDEX messages_conversation_order ON messages(" +
                "conversation_id, client_created_at, sender_identity_ref, sender_device_id, " +
                "sender_sequence, message_id)"
        )
    }

    private fun addMessageOperationId(database: SQLiteDatabase) {
        migrateMessageOperationId(database)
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

    private fun addLocalAccountId(database: SQLiteDatabase) {
        database.execSQL(
            "ALTER TABLE conversations ADD COLUMN local_account_id TEXT NOT NULL DEFAULT ''"
        )
    }

    private fun android.database.Cursor.toLocalFileTransfer() = LocalFileTransfer(
        transferId = getString(0),
        serverOrigin = getString(1),
        localAccountId = getString(2),
        conversationId = getString(3),
        remoteIdentityId = getString(4),
        remoteDeviceId = getString(5),
        fileName = getString(6),
        mimeType = getString(7),
        fileSize = getLong(8),
        totalChunks = getInt(9),
        chunkSize = getInt(10),
        fileSha256 = getString(11),
        direction = getString(12),
        state = getString(13),
        privatePath = getString(14),
        createdAt = getLong(15),
        updatedAt = getLong(16),
        audioFilePath = if (isNull(17)) null else getString(17),
        audioFileSize = if (isNull(18)) null else getLong(18),
        audioDurationMs = if (isNull(19)) null else getLong(19),
        audioBitrate = if (isNull(20)) null else getInt(20),
        audioSampleRate = if (isNull(21)) null else getInt(21),
        audioChannelCount = if (isNull(22)) null else getInt(22),
        audioFileSha256 = if (isNull(23)) null else getString(23),
        audioIsZip = getInt(24) == 1
    )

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
        const val DATABASE_VERSION = 25
        const val HISTORY_CHANGE_RETENTION_MILLIS = 7L * 24 * 60 * 60 * 1000
        const val DELETED_MESSAGE_PLACEHOLDER = "Este mensaje fue eliminado"
        const val DEFAULT_STICKER_PACK_NAME = "Mis stickers"
        const val KEY_PREFERENCES = "jchat_local_database"
        const val ENCRYPTED_KEY = "wrapped_database_key"
        const val KEY_ALIAS = "jchat_local_database_key"
        const val ANDROID_KEY_STORE = "AndroidKeyStore"
        const val KEY_TRANSFORMATION = "AES/GCM/NoPadding"
        const val KEY_SIZE = 32
        const val IV_LENGTH = 12
        const val TAG_LENGTH_BITS = 128
        val DELIVERY_STATES =
            setOf("PENDING", "SENDING", "QUEUED", "SENT", "DELIVERED", "FAILED")
        private const val CALL_ACCESS_RULE_WHERE =
            "server_origin = ? AND local_account_id = ? AND owner_identity_id = ? AND peer_identity_id = ?"
        val RECOVERY_STATES = setOf("UNCONFIGURED", "PENDING", "REGISTERED", "REVOKED", "ERROR")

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
                peer_identity_id TEXT,
                peer_device_id TEXT,
                persistence_mode TEXT NOT NULL DEFAULT 'NONE'
                    CHECK(persistence_mode IN ('NONE', 'RUST_RAM', 'POSTGRESQL')),
                e2ee_enabled INTEGER NOT NULL DEFAULT 0,
                notifications_enabled INTEGER NOT NULL DEFAULT 1,
                notification_sound_uri TEXT,
                vibration_enabled INTEGER NOT NULL DEFAULT 1,
                video_compression_mode TEXT NOT NULL DEFAULT 'ORIGINAL',
                audio_transfer_mode TEXT NOT NULL DEFAULT 'ORIGINAL',
                local_account_id TEXT NOT NULL DEFAULT ''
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
                operation_id TEXT NOT NULL,
                conversation_id TEXT NOT NULL REFERENCES conversations(conversation_id) ON DELETE CASCADE,
                sender_identity_ref TEXT NOT NULL,
                sender_device_id TEXT,
                sender_is_local INTEGER NOT NULL DEFAULT 0,
                created_at INTEGER NOT NULL,
                client_created_at INTEGER NOT NULL,
                sender_sequence INTEGER,
                accepted_at INTEGER,
                delivered_at INTEGER,
                server_sequence INTEGER,
                plaintext TEXT NOT NULL,
                encrypted_envelope BLOB NOT NULL,
                encryption_mode TEXT NOT NULL CHECK (encryption_mode IN ('PLAINTEXT', 'E2EE')),
                read_at INTEGER,
                delivery_diagnostic TEXT,
                delivery_state TEXT NOT NULL CHECK (
                    delivery_state IN ('PENDING', 'SENDING', 'QUEUED', 'SENT', 'DELIVERED', 'FAILED')
                )
            )
            """.trimIndent(),
            """
            CREATE TABLE call_logs (
                call_id TEXT NOT NULL,
                conversation_id TEXT NOT NULL
                    REFERENCES conversations(conversation_id) ON DELETE CASCADE,
                peer_identity_id TEXT NOT NULL,
                created_at INTEGER NOT NULL,
                diagnostic TEXT NOT NULL,
                PRIMARY KEY (conversation_id, call_id)
            )
            """.trimIndent(),
            """
            CREATE INDEX call_logs_conversation_time
            ON call_logs(conversation_id, created_at)
            """.trimIndent(),
            """
            CREATE UNIQUE INDEX messages_operation_id ON messages(operation_id)
            """.trimIndent(),
            """
            CREATE INDEX messages_conversation_time
            ON messages(conversation_id, client_created_at, sender_identity_ref,
                sender_device_id, sender_sequence, message_id)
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
            CREATE TABLE message_sequences (
                conversation_id TEXT NOT NULL REFERENCES conversations(conversation_id) ON DELETE CASCADE,
                sender_device_id TEXT NOT NULL,
                next_sequence INTEGER NOT NULL,
                PRIMARY KEY(conversation_id, sender_device_id)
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
            """.trimIndent(),
            """
            CREATE TABLE local_identity_keys (
                identity_ref TEXT PRIMARY KEY NOT NULL,
                identity_key_id TEXT NOT NULL UNIQUE,
                public_key BLOB NOT NULL CHECK(length(public_key) = 32),
                private_seed BLOB NOT NULL CHECK(length(private_seed) = 32),
                created_at INTEGER NOT NULL
            )
            """.trimIndent(),
            """
            CREATE TABLE local_device_keys (
                device_key_id TEXT PRIMARY KEY NOT NULL,
                identity_ref TEXT NOT NULL REFERENCES local_identity_keys(identity_ref) ON DELETE CASCADE,
                server_origin TEXT NOT NULL REFERENCES servers(server_origin) ON DELETE CASCADE,
                remote_user_id TEXT NOT NULL,
                public_key BLOB NOT NULL CHECK(length(public_key) = 32),
                private_seed BLOB NOT NULL CHECK(length(private_seed) = 32),
                device_id TEXT,
                status TEXT NOT NULL CHECK(status IN ('PENDING', 'ACTIVE', 'REVOKED')),
                created_at INTEGER NOT NULL,
                UNIQUE(identity_ref, server_origin, remote_user_id, device_key_id)
            )
            """.trimIndent(),
            """
            CREATE INDEX local_device_keys_account_status
            ON local_device_keys(server_origin, remote_user_id, identity_ref, status)
            """.trimIndent(),
            """
            CREATE TABLE standalone_device_keys (
                device_key_id TEXT PRIMARY KEY NOT NULL,
                identity_ref TEXT NOT NULL,
                server_origin TEXT NOT NULL REFERENCES servers(server_origin) ON DELETE CASCADE,
                remote_user_id TEXT NOT NULL,
                public_key BLOB NOT NULL CHECK(length(public_key) = 32),
                private_seed BLOB NOT NULL CHECK(length(private_seed) = 32),
                device_id TEXT,
                status TEXT NOT NULL CHECK(status IN ('PENDING', 'ACTIVE', 'REVOKED')),
                created_at INTEGER NOT NULL,
                UNIQUE(identity_ref, server_origin, remote_user_id, device_key_id)
            )
            """.trimIndent(),
            """
            CREATE TABLE identity_recovery_state (
                server_origin TEXT NOT NULL REFERENCES servers(server_origin) ON DELETE CASCADE,
                remote_user_id TEXT NOT NULL,
                identity_ref TEXT NOT NULL,
                status TEXT NOT NULL CHECK(
                    status IN ('UNCONFIGURED', 'PENDING', 'REGISTERED', 'REVOKED', 'ERROR')
                ),
                key_id TEXT,
                protocol_version INTEGER,
                configured_at INTEGER,
                updated_at INTEGER NOT NULL,
                PRIMARY KEY(server_origin, remote_user_id, identity_ref)
            )
            """.trimIndent()
        )
    }
}
