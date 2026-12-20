package com.example.jchat.data.realtime

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64

internal object HistoryTransferProtocol {
    const val MAX_BLOCK_BYTES = 256 * 1024
    const val MAX_SNAPSHOT_BYTES = 256 * 1024 * 1024
    const val MAX_BLOCKS = 32_768
    const val TRANSFER_TTL_MILLIS = 15 * 60 * 1000L

    fun requestSigningBytes(
        transferId: String,
        senderIdentityId: String,
        senderDeviceId: String,
        recipientIdentityId: String,
        recipientDeviceId: String
    ) = canonical(
        "JCHAT_HISTORY_TRANSFER_REQUEST_V1",
        "transfer_id=$transferId",
        "sender_identity_id=$senderIdentityId",
        "sender_device_id=$senderDeviceId",
        "recipient_identity_id=$recipientIdentityId",
        "recipient_device_id=$recipientDeviceId"
    )

    fun startSigningBytes(
        transferId: String,
        snapshotId: String,
        cutoffCursor: String,
        totalBlocks: Int,
        snapshotHash: String,
        senderIdentityId: String,
        senderDeviceId: String,
        recipientIdentityId: String,
        recipientDeviceId: String
    ) = canonical(
        "JCHAT_HISTORY_TRANSFER_START_V1",
        "transfer_id=$transferId",
        "snapshot_id=$snapshotId",
        "snapshot_cutoff_cursor=$cutoffCursor",
        "total_blocks=$totalBlocks",
        "snapshot_hash=$snapshotHash",
        "sender_identity_id=$senderIdentityId",
        "sender_device_id=$senderDeviceId",
        "recipient_identity_id=$recipientIdentityId",
        "recipient_device_id=$recipientDeviceId"
    )

    fun blockSigningBytes(
        transferId: String,
        snapshotId: String,
        blockId: String,
        blockIndex: Int,
        totalBlocks: Int,
        blockHash: String
    ) = canonical(
        "JCHAT_HISTORY_TRANSFER_BLOCK_V1",
        "transfer_id=$transferId",
        "snapshot_id=$snapshotId",
        "block_id=$blockId",
        "block_index=$blockIndex",
        "total_blocks=$totalBlocks",
        "block_hash=$blockHash"
    )

    fun ackSigningBytes(
        transferId: String,
        snapshotId: String,
        blockId: String,
        blockIndex: Int,
        blockHash: String,
        recipientIdentityId: String,
        recipientDeviceId: String
    ) = canonical(
        "JCHAT_HISTORY_TRANSFER_ACK_V1",
        "transfer_id=$transferId",
        "snapshot_id=$snapshotId",
        "block_id=$blockId",
        "block_index=$blockIndex",
        "block_hash=$blockHash",
        "recipient_identity_id=$recipientIdentityId",
        "recipient_device_id=$recipientDeviceId"
    )

    fun resumeSigningBytes(
        transferId: String,
        snapshotId: String,
        receivedBlocks: List<Int>,
        recipientIdentityId: String,
        recipientDeviceId: String
    ) = canonical(
        "JCHAT_HISTORY_TRANSFER_RESUME_V1",
        "transfer_id=$transferId",
        "snapshot_id=$snapshotId",
        "received_blocks=${receivedBlocks.joinToString(",")}",
        "recipient_identity_id=$recipientIdentityId",
        "recipient_device_id=$recipientDeviceId"
    )

    fun cancelSigningBytes(
        transferId: String,
        reason: String,
        senderIdentityId: String,
        senderDeviceId: String,
        recipientIdentityId: String,
        recipientDeviceId: String
    ) = canonical(
        "JCHAT_HISTORY_TRANSFER_CANCEL_V1",
        "transfer_id=$transferId",
        "reason=$reason",
        "sender_identity_id=$senderIdentityId",
        "sender_device_id=$senderDeviceId",
        "recipient_identity_id=$recipientIdentityId",
        "recipient_device_id=$recipientDeviceId"
    )

    fun completeSigningBytes(
        transferId: String,
        snapshotId: String,
        snapshotHash: String,
        recipientIdentityId: String,
        recipientDeviceId: String
    ) = canonical(
        "JCHAT_HISTORY_TRANSFER_COMPLETE_V1",
        "transfer_id=$transferId",
        "snapshot_id=$snapshotId",
        "snapshot_hash=$snapshotHash",
        "recipient_identity_id=$recipientIdentityId",
        "recipient_device_id=$recipientDeviceId"
    )

    fun encode(bytes: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    fun decode(value: String): ByteArray = Base64.getUrlDecoder().decode(value)

    fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes)
        .joinToString("") { byte -> "%02x".format(byte) }

    private fun canonical(vararg lines: String): ByteArray =
        lines.joinToString("\n").toByteArray(StandardCharsets.UTF_8)
}
