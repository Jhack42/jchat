package com.example.jchat.data.local

data class MessageOrderKey(
    val clientCreatedAt: Long,
    val senderIdentityRef: String,
    val senderDeviceId: String?,
    val senderSequence: Long?,
    val messageId: String
)

fun List<LocalMessage>.sortedByMessageOrder(): List<LocalMessage> =
    sortedWith(::compareMessages)

fun LocalMessage.messageOrderKey(): MessageOrderKey = MessageOrderKey(
    clientCreatedAt = clientCreatedAt,
    senderIdentityRef = senderIdentityRef,
    senderDeviceId = senderDeviceId,
    senderSequence = senderSequence,
    messageId = id
)

fun compareMessages(left: LocalMessage, right: LocalMessage): Int =
    compareMessageOrderKeys(left.messageOrderKey(), right.messageOrderKey())

fun compareMessageOrderKeys(left: MessageOrderKey, right: MessageOrderKey): Int =
    compareValuesBy(
        left,
        right,
        { it.clientCreatedAt },
        { it.senderIdentityRef },
        { it.senderDeviceId.orEmpty() },
        { it.senderSequence ?: 0L },
        { it.messageId }
    )
