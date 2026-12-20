package com.example.jchat.data.local

import org.json.JSONArray
import org.json.JSONObject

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

fun HistorySnapshot.toTransferBytes(): ByteArray {
    val conversationJson = JSONArray().apply {
        conversations.forEach { conversation ->
            put(
                JSONObject()
                    .put("conversationId", conversation.conversationId)
                    .put("serverOrigin", conversation.serverOrigin)
                    .put("kind", conversation.kind)
                    .put("title", conversation.title)
                    .put("peerIdentityId", conversation.peerIdentityId ?: JSONObject.NULL)
                    .put("peerDeviceId", conversation.peerDeviceId ?: JSONObject.NULL)
                    .put("members", JSONArray(conversation.members))
            )
        }
    }
    val messageJson = JSONArray().apply {
        messages.forEach { message ->
            put(
                JSONObject()
                    .put("messageId", message.messageId)
                    .put("operationId", message.operationId)
                    .put("conversationId", message.conversationId)
                    .put("senderIdentityRef", message.senderIdentityRef)
                    .put("senderDeviceId", message.senderDeviceId ?: JSONObject.NULL)
                    .put("createdAt", message.createdAt)
                    .put("clientCreatedAt", message.clientCreatedAt)
                    .put("senderSequence", message.senderSequence ?: JSONObject.NULL)
                    .put("acceptedAt", message.acceptedAt ?: JSONObject.NULL)
                    .put("deliveredAt", message.deliveredAt ?: JSONObject.NULL)
                    .put("serverSequence", message.serverSequence ?: JSONObject.NULL)
                    .put("plaintext", message.plaintext)
                    .put("payloadBase64", message.payloadBase64)
                    .put("deliveryState", message.deliveryState)
                    .put("readAt", message.readAt ?: JSONObject.NULL)
                    .put("isMine", message.isMine)
                    .put("encryptionMode", message.encryptionMode)
                    .put("deletedForEveryone", message.deletedForEveryone)
            )
        }
    }
    return JSONObject()
        .put("snapshotId", snapshotId)
        .put("localIdentityId", localIdentityId)
        .put("snapshotCutoffCursor", snapshotCutoffCursor)
        .put("conversations", conversationJson)
        .put("messages", messageJson)
        .toString()
        .toByteArray(Charsets.UTF_8)
}

data class HistoryMessageChange(
    val cursor: Long,
    val operationId: String,
    val messageId: String,
    val conversationId: String,
    val action: String
)
