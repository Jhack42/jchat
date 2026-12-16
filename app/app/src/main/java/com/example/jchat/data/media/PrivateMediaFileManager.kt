package com.example.jchat.data.media

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID

class PrivateMediaFileManager(context: Context) {
    private val stickerFilesDirectory = File(context.applicationContext.filesDir, "stickers")
    private val gifFilesDirectory = File(context.applicationContext.filesDir, "gifs")

    fun savePackSticker(
        serverOrigin: String,
        localAccountId: String,
        packId: String,
        stickerId: String,
        bytes: ByteArray
    ): String {
        requireUuid(packId)
        requireUuid(stickerId)
        return writeScopedFile(
            stickerFilesDirectory,
            serverOrigin,
            localAccountId,
            "packs/$packId/$stickerId.png",
            bytes
        )
    }

    fun saveReceivedSticker(
        serverOrigin: String,
        localAccountId: String,
        format: String,
        bytes: ByteArray
    ): String {
        require(format == "PNG" || format == "WEBP") {
            "El formato del sticker no es compatible."
        }
        val extension = if (format == "PNG") "png" else "webp"
        return writeScopedFile(
            stickerFilesDirectory,
            serverOrigin,
            localAccountId,
            "received/${UUID.randomUUID()}.$extension",
            bytes
        )
    }

    fun readSticker(
        serverOrigin: String,
        localAccountId: String,
        relativePath: String
    ): ByteArray {
        val file = resolveScopedFile(
            stickerFilesDirectory,
            serverOrigin,
            localAccountId,
            relativePath,
            STICKER_PATH_PATTERN
        )
        require(file.isFile) { "El archivo local del sticker ya no existe." }
        return file.readBytes()
    }

    fun deleteSticker(
        serverOrigin: String,
        localAccountId: String,
        relativePath: String
    ) {
        val file = resolveScopedFile(
            stickerFilesDirectory,
            serverOrigin,
            localAccountId,
            relativePath,
            STICKER_PATH_PATTERN
        )
        if (file.exists() && !file.delete()) {
            throw IllegalStateException("No se pudo eliminar el archivo local del sticker.")
        }
    }

    fun saveGif(
        serverOrigin: String,
        localAccountId: String,
        gifId: String,
        bytes: ByteArray
    ): String {
        requireUuid(gifId)
        return writeScopedFile(
            gifFilesDirectory,
            serverOrigin,
            localAccountId,
            "library/$gifId.gif",
            bytes
        )
    }

    fun saveReceivedGif(
        serverOrigin: String,
        localAccountId: String,
        bytes: ByteArray
    ): String = writeScopedFile(
        gifFilesDirectory,
        serverOrigin,
        localAccountId,
        "received/${UUID.randomUUID()}.gif",
        bytes
    )

    fun readGif(
        serverOrigin: String,
        localAccountId: String,
        relativePath: String
    ): ByteArray {
        val file = resolveScopedFile(
            gifFilesDirectory,
            serverOrigin,
            localAccountId,
            relativePath,
            GIF_PATH_PATTERN
        )
        require(file.isFile) { "El archivo GIF local ya no existe." }
        return file.readBytes()
    }

    fun deleteGif(
        serverOrigin: String,
        localAccountId: String,
        relativePath: String
    ) {
        val file = resolveScopedFile(
            gifFilesDirectory,
            serverOrigin,
            localAccountId,
            relativePath,
            GIF_PATH_PATTERN
        )
        if (file.exists() && !file.delete()) {
            throw IllegalStateException("No se pudo eliminar el archivo GIF local.")
        }
    }

    private fun writeScopedFile(
        filesDirectory: File,
        serverOrigin: String,
        localAccountId: String,
        relativePath: String,
        bytes: ByteArray
    ): String {
        require(bytes.isNotEmpty()) { "El archivo multimedia está vacío." }
        val pattern = if (filesDirectory == stickerFilesDirectory) {
            STICKER_PATH_PATTERN
        } else {
            GIF_PATH_PATTERN
        }
        val target = resolveScopedFile(
            filesDirectory,
            serverOrigin,
            localAccountId,
            relativePath,
            pattern
        )
        val parent = target.parentFile
            ?: error("No se pudo resolver el directorio local del archivo multimedia.")
        if (!parent.exists() && !parent.mkdirs()) {
            error("No se pudo crear el directorio local multimedia.")
        }
        val temporary = File(parent, ".${target.name}.tmp")
        try {
            FileOutputStream(temporary).use { output ->
                output.write(bytes)
                output.fd.sync()
            }
            if (!temporary.renameTo(target)) {
                error("No se pudo guardar el archivo multimedia local.")
            }
        } finally {
            if (temporary.exists() && !temporary.delete()) {
                throw IllegalStateException("No se pudo limpiar el archivo multimedia temporal.")
            }
        }
        return relativePath
    }

    private fun resolveScopedFile(
        filesDirectory: File,
        serverOrigin: String,
        localAccountId: String,
        relativePath: String,
        pathPattern: Regex
    ): File {
        require(serverOrigin.isNotBlank() && localAccountId.isNotBlank()) {
            "Falta el contexto de cuenta o servidor del archivo multimedia."
        }
        require(relativePath.matches(pathPattern)) {
            "La ruta local del archivo multimedia no es válida."
        }
        val scope = sha256("${serverOrigin.trimEnd('/')}\n$localAccountId")
        val root = File(filesDirectory, scope).canonicalFile
        val resolved = File(root, relativePath).canonicalFile
        require(resolved.path.startsWith(root.path + File.separator)) {
            "La ruta sale del almacenamiento local permitido."
        }
        return resolved
    }

    private fun requireUuid(value: String) {
        require(UUID.fromString(value).toString().equals(value, ignoreCase = true)) {
            "El identificador multimedia no es válido."
        }
    }

    private fun sha256(value: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private companion object {
        val STICKER_PATH_PATTERN = Regex(
            "(?:packs/[0-9a-fA-F-]{36}/[0-9a-fA-F-]{36}\\.png|" +
                "received/[0-9a-fA-F-]{36}\\.(?:png|webp))"
        )
        val GIF_PATH_PATTERN = Regex(
            "(?:library/[0-9a-fA-F-]{36}\\.gif|received/[0-9a-fA-F-]{36}\\.gif)"
        )
    }
}
