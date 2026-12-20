package com.example.jchat.data.local

data class LocalHistoryTransfer(
    val transferId: String,
    val localAccountId: String,
    val serverOrigin: String,
    val snapshotId: String,
    val snapshotCutoffCursor: Long,
    val totalBlocks: Int,
    val snapshotHash: String,
    val identityId: String,
    val senderDeviceId: String,
    val recipientDeviceId: String,
    val expiresAt: Long
)

data class LocalHistoryTransferBlock(
    val index: Int,
    val blockHash: String,
    val payload: ByteArray,
    val acknowledged: Boolean
)
