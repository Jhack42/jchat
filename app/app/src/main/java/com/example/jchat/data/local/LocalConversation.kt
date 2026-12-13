package com.example.jchat.data.local

data class LocalConversation(
    val id: String,
    val title: String,
    val group: Boolean,
    val lastMessage: String?,
    val lastActivityAt: Long,
    val remoteUserId: String? = null
)

data class LocalMessage(
    val id: String,
    val senderIdentityRef: String,
    val createdAt: Long,
    val plaintext: String,
    val deliveryState: String,
    val isMine: Boolean
)

data class PendingPacket(
    val messageId: String,
    val routeServerOrigin: String,
    val encryptedEnvelope: ByteArray,
    val createdAt: Long
)
