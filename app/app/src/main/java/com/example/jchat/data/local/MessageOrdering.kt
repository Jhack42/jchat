package com.example.jchat.data.local

fun List<LocalMessage>.sortedByMessageOrder(): List<LocalMessage> =
    sortedWith(::compareMessages)

fun compareMessages(left: LocalMessage, right: LocalMessage): Int =
    compareValuesBy(
        left,
        right,
        { it.clientCreatedAt },
        { it.senderIdentityRef },
        { it.senderDeviceId.orEmpty() },
        { it.senderSequence ?: 0L },
        { it.id }
    )
