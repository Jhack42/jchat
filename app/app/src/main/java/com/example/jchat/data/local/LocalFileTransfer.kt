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
    val updatedAt: Long,
    val audioFilePath: String? = null,
    val audioFileSize: Long? = null,
    val audioDurationMs: Long? = null,
    val audioBitrate: Int? = null,
    val audioSampleRate: Int? = null,
    val audioChannelCount: Int? = null,
    val audioFileSha256: String? = null,
    val audioIsZip: Boolean = false
) {
    val isMp3Audio: Boolean
        get() = mimeType.equals("audio/mpeg", true) || audioIsZip
}
