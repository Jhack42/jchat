package com.example.jchat.data.local

data class LocalConversation(
    val id: String,
    val title: String,
    val group: Boolean,
    val lastMessage: String?,
    val lastActivityAt: Long,
    val remoteUserId: String? = null,
    val peerIdentityId: String? = null,
    val peerDeviceId: String? = null,
    val persistenceMode: MessagePersistenceMode = MessagePersistenceMode.NONE,
    val e2eeEnabled: Boolean = false,
    val notificationsEnabled: Boolean = true,
    val notificationSoundUri: String? = null,
    val vibrationEnabled: Boolean = true,
    val videoCompressionMode: VideoCompressionMode = VideoCompressionMode.ORIGINAL,
    val audioTransferMode: AudioTransferMode = AudioTransferMode.ORIGINAL,
    val unreadCount: Int = 0,
    val peerUsername: String? = null,
    val peerEmail: String? = null,
    val localContactName: String? = null,
    val routeServerOrigin: String? = null
)

enum class MessagePersistenceMode(val databaseValue: String) {
    NONE("NONE"),
    RUST_RAM("RUST_RAM"),
    POSTGRESQL("POSTGRESQL");

    companion object {
        fun fromDatabase(value: String): MessagePersistenceMode =
            entries.firstOrNull { it.databaseValue == value }
                ?: error("Modo de persistencia no válido.")
    }
}

enum class MessageEncryptionMode(val databaseValue: String) {
    PLAINTEXT("PLAINTEXT"),
    E2EE("E2EE");

    companion object {
        fun fromDatabase(value: String): MessageEncryptionMode =
            entries.firstOrNull { it.databaseValue == value }
                ?: error("Modo de cifrado de mensaje no válido.")
    }
}

enum class VideoCompressionMode(val databaseValue: String) {
    ORIGINAL("ORIGINAL"),
    COMPRESS("COMPRESS"),
    ASK("ASK");

    companion object {
        fun fromDatabase(value: String): VideoCompressionMode =
            entries.firstOrNull { it.databaseValue == value } ?: ORIGINAL
    }
}

enum class AudioTransferMode(val databaseValue: String) {
    ORIGINAL("ORIGINAL"),
    ZIP("ZIP"),
    ASK("ASK");

    companion object {
        fun fromDatabase(value: String): AudioTransferMode =
            entries.firstOrNull { it.databaseValue == value } ?: ORIGINAL
    }
}

data class LocalMessage(
    val id: String,
    val senderIdentityRef: String,
    val senderDeviceId: String?,
    val createdAt: Long,
    val clientCreatedAt: Long,
    val senderSequence: Long?,
    val acceptedAt: Long?,
    val deliveredAt: Long?,
    val serverSequence: Long?,
    val plaintext: String,
    val deliveryState: String,
    val readAt: Long?,
    val isMine: Boolean,
    val encryptionMode: MessageEncryptionMode = MessageEncryptionMode.PLAINTEXT,
    val deliveryDiagnostic: String? = null,
    val isDeletedForEveryone: Boolean = false
)

data class LocalCallLog(
    val callId: String,
    val conversationId: String,
    val peerIdentityId: String,
    val createdAt: Long,
    val diagnostic: String
)

data class StoredImageAttachment(
    val message: LocalMessage,
    val sizeBytes: Long
)

data class ConversationSettings(
    val e2eeEnabled: Boolean,
    val notificationsEnabled: Boolean,
    val notificationSoundUri: String?,
    val vibrationEnabled: Boolean,
    val persistenceMode: MessagePersistenceMode,
    val videoCompressionMode: VideoCompressionMode = VideoCompressionMode.ORIGINAL,
    val audioTransferMode: AudioTransferMode = AudioTransferMode.ORIGINAL
)

data class PendingPacket(
    val messageId: String,
    val operationId: String,
    val conversationId: String,
    val routeServerOrigin: String,
    val encryptedEnvelope: ByteArray,
    val createdAt: Long,
    val senderSequence: Long?,
    val recipientIdentityId: String?,
    val recipientDeviceId: String?,
    val remoteUserId: String?
)

data class ConversationMigrationIssue(
    val conversationId: String,
    val reason: String
)
