package com.example.jchat.data.local

data class HistorySnapshot(
    val snapshotId: String,
    val localAccountId: String,
    val localIdentityId: String,
    val snapshotCutoffCursor: String,
    val conversations: List<HistorySnapshotConversation>,
    val messages: List<HistorySnapshotMessage>
)

data class HistorySnapshotConversation(
    val conversationId: String,
    val serverOrigin: String,
    val kind: String,
    val title: String,
    val peerIdentityId: String?,
    val peerDeviceId: String?,
    val members: List<String>
)

data class HistorySnapshotMessage(
    val messageId: String,
    val operationId: String,
    val conversationId: String,
    val senderIdentityRef: String,
    val senderDeviceId: String?,
    val createdAt: Long,
    val clientCreatedAt: Long,
    val senderSequence: Long?,
    val acceptedAt: Long?,
    val deliveredAt: Long?,
    val serverSequence: Long?,
    val plaintext: String,
    val payloadBase64: String,
    val deliveryState: String,
    val readAt: Long?,
    val isMine: Boolean,
    val encryptionMode: String,
    val deletedForEveryone: Boolean
)

data class HistoryMessageChange(
    val cursor: Long,
    val operationId: String,
    val messageId: String,
    val conversationId: String,
    val action: String
)
