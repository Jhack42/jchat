package com.example.jchat.data.media

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import com.example.jchat.data.local.LocalFileTransfer
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.UUID

class FileTransferFiles(private val filesDir: File) {
    data class PreparedFile(val name: String, val mimeType: String, val size: Long, val sha256: String, val path: String)

    fun prepareOutgoing(
        resolver: ContentResolver,
        uri: Uri,
        serverOrigin: String,
        accountId: String,
        transferId: String,
        maxBytes: Long = MAX_FILE_SIZE,
        displayNameOverride: String? = null,
        mimeTypeOverride: String? = null,
        conversationId: String? = null,
        pathSuffix: String = "source"
    ): PreparedFile {
        requireUuid(transferId)
        val name = displayNameOverride?.let(::safeDisplayName)
            ?: displayName(resolver, uri)
        val mime = mimeTypeOverride?.takeIf(String::isNotBlank)
            ?: resolver.getType(uri)?.takeIf(String::isNotBlank)
            ?: "application/octet-stream"
        val input = resolver.openInputStream(uri)
            ?: error("No se pudo abrir el archivo seleccionado.")
        return input.use {
            copyOutgoing(
                it, serverOrigin, accountId, transferId, name, mime, maxBytes,
                conversationId, pathSuffix
            )
        }
    }

    fun prepareOutgoingFile(
        source: File,
        serverOrigin: String,
        accountId: String,
        transferId: String,
        displayName: String,
        mimeType: String,
        maxBytes: Long = MAX_FILE_SIZE,
        conversationId: String? = null,
        pathSuffix: String = "source"
    ): PreparedFile {
        require(source.isFile) { "El video comprimido ya no está disponible." }
        return FileInputStream(source).use {
            copyOutgoing(
                it,
                serverOrigin,
                accountId,
                transferId,
                safeDisplayName(displayName),
                mimeType,
                maxBytes,
                conversationId,
                pathSuffix
            )
        }
    }

    fun displayName(resolver: ContentResolver, uri: Uri): String =
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
            ?.takeIf(String::isNotBlank)
            ?.let(::safeDisplayName)
            ?: "attachment"

    fun sourceSize(resolver: ContentResolver, uri: Uri): Long? {
        val metadataSize = resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else null
            }
            ?.takeIf { it > 0L }
        if (metadataSize != null) return metadataSize
        return resolver.openAssetFileDescriptor(uri, "r")
            ?.use { descriptor -> descriptor.length.takeIf { it > 0L } }
    }

    fun createCompressionOutput(
        serverOrigin: String,
        accountId: String,
        transferId: String,
        conversationId: String? = null
    ): File {
        requireUuid(transferId)
        val output = resolve(serverOrigin, accountId, "$transferId.compressed", conversationId)
        val parent = output.parentFile
            ?: error("No se pudo resolver el directorio del video comprimido.")
        check(parent.exists() || parent.mkdirs()) {
            "No se pudo crear el directorio del video comprimido."
        }
        return output
    }

    fun createAudioOutput(
        serverOrigin: String,
        accountId: String,
        transferId: String,
        conversationId: String
    ): File {
        requireUuid(transferId)
        val output = resolve(serverOrigin, accountId, "$transferId.audio", conversationId)
        val parent = output.parentFile ?: error("No se pudo resolver el directorio del audio.")
        check(parent.exists() || parent.mkdirs()) { "No se pudo crear el directorio del audio." }
        if (output.exists()) {
            check(output.delete()) { "No se pudo limpiar una extracción de audio anterior." }
        }
        return output
    }

    fun fileForPath(
        serverOrigin: String,
        accountId: String,
        relativePath: String,
        conversationId: String
    ): File = resolve(serverOrigin, accountId, relativePath, conversationId)

    fun deleteCompressionOutput(
        serverOrigin: String,
        accountId: String,
        transferId: String,
        conversationId: String? = null
    ) {
        requireUuid(transferId)
        resolve(serverOrigin, accountId, "$transferId.compressed", conversationId).delete()
    }

    private fun copyOutgoing(
        input: InputStream,
        serverOrigin: String,
        accountId: String,
        transferId: String,
        name: String,
        mimeType: String,
        maxBytes: Long,
        conversationId: String?,
        pathSuffix: String
    ): PreparedFile {
        requireUuid(transferId)
        require(pathSuffix in setOf("source", "audio"))
        val target = resolve(serverOrigin, accountId, "$transferId.$pathSuffix", conversationId)
        val temporary = resolve(serverOrigin, accountId, "$transferId.$pathSuffix.tmp", conversationId)
        target.parentFile?.let { check(it.exists() || it.mkdirs()) }
        val digest = MessageDigest.getInstance("SHA-256")
        var size = 0L
        try {
            FileOutputStream(temporary).use { output ->
                val buffer = ByteArray(BUFFER_SIZE)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    size = Math.addExact(size, read.toLong())
                    require(size <= maxBytes) { "El archivo supera el límite de 3 GiB." }
                    digest.update(buffer, 0, read)
                    output.write(buffer, 0, read)
                }
                output.fd.sync()
            }
        } catch (failure: Exception) {
            temporary.delete()
            target.delete()
            throw failure
        }
        if (size == 0L) {
            temporary.delete()
            target.delete()
            error("El archivo está vacío.")
        }
        if (!temporary.renameTo(target)) {
            temporary.delete()
            error("No se pudo completar la copia privada del archivo.")
        }
        return PreparedFile(name, mimeType, size, digest.digest().hex(), relativePath(target, serverOrigin, accountId, conversationId))
    }

    fun createReceiverFile(
        serverOrigin: String,
        accountId: String,
        transferId: String,
        fileSize: Long,
        conversationId: String? = null
    ): String {
        requireUuid(transferId)
        require(fileSize in 1..MAX_FILE_SIZE)
        val target = resolve(serverOrigin, accountId, "$transferId.part", conversationId)
        target.parentFile?.let { check(it.exists() || it.mkdirs()) }
        RandomAccessFile(target, "rw").use { file ->
            file.setLength(fileSize)
            file.fd.sync()
        }
        return target.name
    }

    fun writeChunk(
        transfer: LocalFileTransfer,
        chunkIndex: Int,
        bytes: ByteArray
    ) {
        require(chunkIndex in 0 until transfer.totalChunks)
        val offset = chunkIndex.toLong() * transfer.chunkSize
        val expected = minOf(transfer.chunkSize.toLong(), transfer.fileSize - offset).toInt()
        require(bytes.size == expected) { "El tamaño del bloque no es válido." }
        RandomAccessFile(
            resolve(
                transfer.serverOrigin,
                transfer.localAccountId,
                transfer.privatePath,
                transfer.conversationId
            ),
            "rw"
        )
            .use { file ->
                file.seek(offset)
                file.write(bytes)
                file.fd.sync()
            }
    }

    fun input(transfer: LocalFileTransfer): InputStream =
        FileInputStream(
            resolve(
                transfer.serverOrigin,
                transfer.localAccountId,
                transfer.privatePath,
                transfer.conversationId
            )
        )

    fun fileFor(transfer: LocalFileTransfer): File =
        resolve(
            transfer.serverOrigin,
            transfer.localAccountId,
            transfer.privatePath,
            transfer.conversationId
        )

    fun audioFileFor(transfer: LocalFileTransfer): File? =
        transfer.audioFilePath?.let {
            resolve(transfer.serverOrigin, transfer.localAccountId, it, transfer.conversationId)
        } ?: if (transfer.mimeType == "audio/mpeg" && transfer.state == "COMPLETE") {
            fileFor(transfer)
        } else {
            null
        }

    fun readChunk(transfer: LocalFileTransfer, index: Int): ByteArray {
        require(index in 0 until transfer.totalChunks)
        val offset = index.toLong() * transfer.chunkSize
        val size = minOf(transfer.chunkSize.toLong(), transfer.fileSize - offset).toInt()
        val result = ByteArray(size)
        RandomAccessFile(
            resolve(
                transfer.serverOrigin,
                transfer.localAccountId,
                transfer.privatePath,
                transfer.conversationId
            ),
            "r"
        )
            .use { file ->
                file.seek(offset)
                file.readFully(result)
            }
        return result
    }

    fun verify(transfer: LocalFileTransfer): Boolean {
        val digest = MessageDigest.getInstance("SHA-256")
        input(transfer).use { stream ->
            val buffer = ByteArray(BUFFER_SIZE)
            var size = 0L
            while (true) {
                val read = stream.read(buffer)
                if (read < 0) break
                size += read
                digest.update(buffer, 0, read)
            }
            return size == transfer.fileSize && digest.digest().hex() == transfer.fileSha256
        }
    }

    fun delete(transfer: LocalFileTransfer) {
        fileFor(transfer).delete()
        transfer.audioFilePath?.let {
            resolve(
                transfer.serverOrigin,
                transfer.localAccountId,
                it,
                transfer.conversationId
            ).delete()
        }
    }

    fun deleteSource(
        serverOrigin: String,
        accountId: String,
        relativePath: String,
        conversationId: String? = null
    ) {
        require(relativePath.matches(Regex("[0-9a-fA-F-]{36}\\.(?:source|audio)")))
        resolve(serverOrigin, accountId, relativePath, conversationId).delete()
    }

    fun cleanupOrphans(
        serverOrigin: String,
        accountId: String,
        retainedPaths: Set<String>,
        olderThanMillis: Long,
        conversationId: String? = null
    ) {
        val directory = scopeDirectory(serverOrigin, accountId, conversationId)
        directory.listFiles()?.forEach { file ->
            if (
                file.name.matches(FILE_PATH_PATTERN) &&
                file.name !in retainedPaths &&
                file.lastModified() < olderThanMillis
            ) {
                file.delete()
            }
        }

    }

    fun cleanupExpiredTransfer(transfer: LocalFileTransfer) {
        delete(transfer)
    }

    private fun resolve(
        serverOrigin: String,
        accountId: String,
        name: String,
        conversationId: String? = null
    ): File {
        require(serverOrigin.isNotBlank() && accountId.isNotBlank())
        require(name.matches(FILE_PATH_PATTERN))
        val root = scopeDirectory(serverOrigin, accountId, conversationId)
        val target = File(root, name).canonicalFile
        require(target.parentFile == root)
        if (conversationId != null && !target.exists()) {
            val legacyRoot = scopeDirectory(serverOrigin, accountId)
            val legacyTarget = File(legacyRoot, name).canonicalFile
            if (legacyTarget.parentFile == legacyRoot && legacyTarget.exists()) return legacyTarget
        }
        return target
    }

    private fun scopeDirectory(
        serverOrigin: String,
        accountId: String,
        conversationId: String? = null
    ): File {
        require(serverOrigin.isNotBlank() && accountId.isNotBlank())
        val scope = sha256("${serverOrigin.trimEnd('/')}\n$accountId")
        val accountDirectory = File(File(filesDir, "file-transfers"), scope).canonicalFile
        val directory = conversationId?.let {
            File(accountDirectory, sha256(it)).canonicalFile
        } ?: accountDirectory
        require(directory.parentFile == accountDirectory || directory == accountDirectory)
        return directory
    }

    private fun relativePath(
        file: File,
        serverOrigin: String,
        accountId: String,
        conversationId: String?
    ): String {
        val root = scopeDirectory(serverOrigin, accountId, conversationId)
        require(file.parentFile == root)
        return file.name
    }

    private fun safeDisplayName(value: String): String =
        value.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[\\p{Cntrl}/\\\\]"), "_")
            .take(240).ifBlank { "attachment" }

    private fun requireUuid(value: String) {
        require(UUID.fromString(value).toString().equals(value, true))
    }

    private fun sha256(value: String): String =
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).hex()

    private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }

    companion object {
        const val CHUNK_SIZE = 256 * 1024
        const val MAX_IN_FLIGHT = 4
        const val MAX_FILE_SIZE = 3L * 1024 * 1024 * 1024
        const val BUFFER_SIZE = 64 * 1024
        private val VIDEO_EXTENSIONS = setOf("3gp", "avi", "m4v", "mkv", "mov", "mp4", "webm")
        private val FILE_PATH_PATTERN =
            Regex("[0-9a-fA-F-]{36}\\.(?:source|source\\.tmp|part|received|compressed|audio|audio\\.tmp)")

        fun isVideo(resolver: ContentResolver, uri: Uri): Boolean {
            if (resolver.getType(uri)?.startsWith("video/") == true) return true
            val name = resolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            } ?: return false
            return name.substringAfterLast('.', "").lowercase() in VIDEO_EXTENSIONS
        }
    }
}
