package com.example.jchat.data.local

data class StickerPack(
    val id: String,
    val name: String,
    val serverOrigin: String,
    val localAccountId: String
)

data class LocalSticker(
    val id: String,
    val packId: String,
    val serverOrigin: String,
    val localAccountId: String,
    val filePath: String,
    val format: String,
    val width: Int,
    val height: Int,
    val sha256: String,
    val sizeBytes: Long
)

data class StoredMessageSticker(
    val messageId: String,
    val serverOrigin: String,
    val localAccountId: String,
    val filePath: String,
    val format: String,
    val width: Int,
    val height: Int,
    val sha256: String,
    val sizeBytes: Long,
    val stickerId: String? = null
)

data class StickerImage(
    val bytes: ByteArray,
    val width: Int,
    val height: Int,
    val format: String,
    val sha256: String
)

data class GifImage(
    val bytes: ByteArray,
    val width: Int,
    val height: Int,
    val sha256: String
)

data class LocalGif(
    val id: String,
    val serverOrigin: String,
    val localAccountId: String,
    val filePath: String,
    val width: Int,
    val height: Int,
    val sha256: String,
    val sizeBytes: Long
)

data class StoredMessageGif(
    val messageId: String,
    val serverOrigin: String,
    val localAccountId: String,
    val filePath: String,
    val width: Int,
    val height: Int,
    val sha256: String,
    val sizeBytes: Long,
    val gifId: String? = null
)
