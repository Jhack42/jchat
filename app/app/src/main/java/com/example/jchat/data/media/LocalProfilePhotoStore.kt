package com.example.jchat.data.media

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.example.jchat.data.local.SqlCipherChatStore
import java.io.File
import java.io.FileOutputStream
import java.io.FileInputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID

data class LocalProfileImageMetadata(
    val sizeBytes: Long,
    val sha256: String,
    val mimeType: String = "image/jpeg"
)

class LocalProfilePhotoStore(
    context: Context,
    private val chatStore: SqlCipherChatStore
) {
    private val appContext = context.applicationContext
    private val profileDirectory = File(appContext.filesDir, PROFILE_DIRECTORY)

    fun saveFromUri(
        serverOrigin: String,
        remoteUserId: String,
        contentResolver: ContentResolver,
        uri: Uri
    ) {
        val processedJpeg = ImageAttachmentProcessor.compressJpeg(contentResolver, uri)
        val bitmap = BitmapFactory.decodeByteArray(processedJpeg, 0, processedJpeg.size)
            ?: error("No se pudo procesar la foto seleccionada.")
        val previousPath = chatStore.profilePhotoPath(serverOrigin, remoteUserId)
        val accountDirectory = File(profileDirectory, accountDirectoryName(serverOrigin, remoteUserId))
        val newDirectory = File(accountDirectory, UUID.randomUUID().toString())
        check(newDirectory.mkdirs()) { "No se pudo guardar la foto en el almacenamiento privado." }

        try {
            writeResizedJpeg(
                bitmap,
                File(newDirectory, AVATAR_FILE),
                AVATAR_MAX_DIMENSION,
                AVATAR_QUALITY
            )
            writeResizedJpeg(
                bitmap,
                File(newDirectory, THUMBNAIL_FILE),
                THUMBNAIL_MAX_DIMENSION,
                THUMBNAIL_QUALITY
            )
        } catch (exception: Exception) {
            deleteDirectoryFiles(newDirectory)
            throw exception
        } finally {
            bitmap.recycle()
        }

        val relativePath = "$PROFILE_DIRECTORY/${accountDirectory.name}/${newDirectory.name}/$AVATAR_FILE"
        try {
            chatStore.saveProfilePhotoPath(serverOrigin, remoteUserId, relativePath)
        } catch (exception: Exception) {
            deleteDirectoryFiles(newDirectory)
            throw exception
        }

        if (previousPath != null && previousPath != relativePath) {
            deleteStoredPhoto(previousPath)
        }
    }

    fun loadThumbnail(serverOrigin: String, remoteUserId: String): Bitmap? {
        val imagePath = chatStore.profilePhotoPath(serverOrigin, remoteUserId) ?: return null
        val imageFile = resolveStoredPath(imagePath)
        val thumbnail = File(imageFile.parentFile, THUMBNAIL_FILE)
        if (!thumbnail.isFile) return null
        return BitmapFactory.decodeFile(thumbnail.absolutePath)
    }

    fun readOptimizedJpeg(serverOrigin: String, remoteUserId: String): ByteArray? {
        val imagePath = chatStore.profilePhotoPath(serverOrigin, remoteUserId) ?: return null
        val imageFile = resolveStoredPath(imagePath)
        require(imageFile.isFile) { "No se encontró el archivo local de la foto." }
        require(imageFile.length() in 1..MAX_SHARED_AVATAR_BYTES) {
            "La foto local supera el tamaño máximo de transferencia."
        }
        val bytes = FileInputStream(imageFile).use { it.readBytes() }
        require(bytes.size.toLong() in 1..MAX_SHARED_AVATAR_BYTES) {
            "La foto local cambió mientras se preparaba la transferencia."
        }
        return bytes
    }

    fun saveReceivedJpeg(
        serverOrigin: String,
        remoteUserId: String,
        jpeg: ByteArray,
        expectedSizeBytes: Long,
        expectedSha256: String
    ) {
        require(jpeg.size.toLong() == expectedSizeBytes) {
            "El tamaño de la foto recibida no coincide con su manifiesto."
        }
        require(jpeg.size.toLong() in 1..MAX_SHARED_AVATAR_BYTES) {
            "La foto recibida supera el tamaño máximo permitido."
        }
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(jpeg)
            .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
        require(digest == expectedSha256) {
            "La huella de la foto recibida no coincide con su manifiesto."
        }
        require(jpeg.size >= 4 &&
            jpeg[0] == 0xFF.toByte() &&
            jpeg[1] == 0xD8.toByte() &&
            jpeg[jpeg.lastIndex - 1] == 0xFF.toByte() &&
            jpeg[jpeg.lastIndex] == 0xD9.toByte()
        ) { "El contenido recibido no tiene formato JPEG." }
        val bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
            ?: error("No se pudo decodificar la foto recibida.")
        val previousPath = chatStore.profilePhotoPath(serverOrigin, remoteUserId)
        val accountDirectory = File(profileDirectory, accountDirectoryName(serverOrigin, remoteUserId))
        val newDirectory = File(accountDirectory, UUID.randomUUID().toString())
        check(newDirectory.mkdirs()) { "No se pudo guardar la foto en el almacenamiento privado." }

        try {
            writeBytes(
                jpeg,
                File(newDirectory, AVATAR_FILE)
            )
            writeResizedJpeg(
                bitmap,
                File(newDirectory, THUMBNAIL_FILE),
                THUMBNAIL_MAX_DIMENSION,
                THUMBNAIL_QUALITY
            )
        } catch (exception: Exception) {
            deleteDirectoryFiles(newDirectory)
            throw exception
        } finally {
            bitmap.recycle()
        }

        val relativePath = "$PROFILE_DIRECTORY/${accountDirectory.name}/${newDirectory.name}/$AVATAR_FILE"
        try {
            chatStore.saveProfilePhotoPath(serverOrigin, remoteUserId, relativePath)
        } catch (exception: Exception) {
            deleteDirectoryFiles(newDirectory)
            throw exception
        }

        if (previousPath != null && previousPath != relativePath) {
            deleteStoredPhoto(previousPath)
        }
    }

    fun metadata(serverOrigin: String, remoteUserId: String): LocalProfileImageMetadata? {
        val imagePath = chatStore.profilePhotoPath(serverOrigin, remoteUserId) ?: return null
        val imageFile = resolveStoredPath(imagePath)
        require(imageFile.isFile) { "No se encontró el archivo local de la foto." }
        val sizeBytes = imageFile.length()
        require(sizeBytes in 1..MAX_SHARED_AVATAR_BYTES) {
            "La foto optimizada supera el tamaño permitido para sus metadatos."
        }
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(imageFile).use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return LocalProfileImageMetadata(
            sizeBytes = sizeBytes,
            sha256 = digest.digest().joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
        )
    }

    fun delete(serverOrigin: String, remoteUserId: String) {
        val imagePath = chatStore.profilePhotoPath(serverOrigin, remoteUserId) ?: return
        chatStore.clearProfilePhotoPath(serverOrigin, remoteUserId)
        deleteStoredPhoto(imagePath)
    }

    private fun deleteStoredPhoto(imagePath: String) {
        val imageFile = resolveStoredPath(imagePath)
        deleteDirectoryFiles(
            checkNotNull(imageFile.parentFile) { "La ruta de la foto no tiene un directorio." }
        )
    }

    private fun resolveStoredPath(imagePath: String): File {
        require(imagePath.startsWith("$PROFILE_DIRECTORY/") && !imagePath.contains("..")) {
            "La ruta local de la foto no es válida."
        }
        val resolved = File(appContext.filesDir, imagePath).canonicalFile
        val root = profileDirectory.canonicalFile
        require(resolved.path.startsWith(root.path + File.separator)) {
            "La foto debe estar dentro del almacenamiento privado de JChat."
        }
        return resolved
    }

    private fun accountDirectoryName(serverOrigin: String, remoteUserId: String): String {
        val identity = "${serverOrigin.trimEnd('/')}\n$remoteUserId".toByteArray(Charsets.UTF_8)
        return MessageDigest.getInstance("SHA-256")
            .digest(identity)
            .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
    }

    private fun resize(bitmap: Bitmap, maxDimension: Int): Bitmap {
        val longestSide = maxOf(bitmap.width, bitmap.height)
        if (longestSide <= maxDimension) return bitmap
        val scale = maxDimension.toFloat() / longestSide
        return Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * scale).toInt().coerceAtLeast(1),
            (bitmap.height * scale).toInt().coerceAtLeast(1),
            true
        )
    }

    private fun writeJpeg(bitmap: Bitmap, destination: File, quality: Int) {
        val temporary = File(destination.parentFile, "${destination.name}.tmp")
        try {
            FileOutputStream(temporary).use { output ->
                check(bitmap.compress(Bitmap.CompressFormat.JPEG, quality, output)) {
                    "No se pudo comprimir la foto de perfil."
                }
                output.flush()
                output.fd.sync()
            }
            try {
                Files.move(
                    temporary.toPath(),
                    destination.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING
                )
            } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                Files.move(
                    temporary.toPath(),
                    destination.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
            }
        } finally {
            Files.deleteIfExists(temporary.toPath())
        }
    }

    private fun writeBytes(bytes: ByteArray, destination: File) {
        val temporary = File(destination.parentFile, "${destination.name}.tmp")
        try {
            FileOutputStream(temporary).use { output ->
                output.write(bytes)
                output.flush()
                output.fd.sync()
            }
            try {
                Files.move(
                    temporary.toPath(),
                    destination.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING
                )
            } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                Files.move(
                    temporary.toPath(),
                    destination.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
            }
        } finally {
            Files.deleteIfExists(temporary.toPath())
        }
    }

    private fun writeResizedJpeg(source: Bitmap, destination: File, maxDimension: Int, quality: Int) {
        val resized = resize(source, maxDimension)
        try {
            writeJpeg(resized, destination, quality)
        } finally {
            if (resized !== source) resized.recycle()
        }
    }

    private fun deleteDirectoryFiles(directory: File) {
        listOf(AVATAR_FILE, THUMBNAIL_FILE, "$AVATAR_FILE.tmp", "$THUMBNAIL_FILE.tmp")
            .forEach { Files.deleteIfExists(File(directory, it).toPath()) }
        Files.deleteIfExists(directory.toPath())
    }

    private companion object {
        const val PROFILE_DIRECTORY = "profile"
        const val AVATAR_FILE = "avatar.jpg"
        const val THUMBNAIL_FILE = "thumbnail.jpg"
        const val AVATAR_MAX_DIMENSION = 512
        const val THUMBNAIL_MAX_DIMENSION = 128
        const val AVATAR_QUALITY = 84
        const val THUMBNAIL_QUALITY = 76
        const val MAX_SHARED_AVATAR_BYTES = 512 * 1024L
    }
}
