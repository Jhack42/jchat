package com.example.jchat.data.local

data class LocalFileTransfer(
    val transferId: String,
    val serverOrigin: String,
    val localAccountId: String,
    val conversationId: String,
    val remoteIdentityId: String,
    val remoteDeviceId: String,
    val fileName: String,
    val mimeType: String,
    val fileSize: Long,
    val totalChunks: Int,
    val chunkSize: Int,
    val fileSha256: String,
    val direction: String,
    val state: String,
    val privatePath: String,
    val createdAt: Long,
    val updatedAt: Long
)
