package com.example.jchat.data.media

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.util.Log
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class Mp3AudioMetadata(
    val durationMs: Long,
    val bitrate: Int?,
    val sampleRate: Int?,
    val channelCount: Int?,
    val fileSize: Long? = null,
    val sha256: String? = null
)

object Mp3TransferProcessor {
    fun inspect(context: Context, uri: Uri, displayName: String, declaredMime: String?): Mp3AudioMetadata? {
        val looksLikeMp3 = displayName.substringAfterLast('.', "").equals("mp3", true) ||
            declaredMime.equals(MIME_MP3, ignoreCase = true)
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, uri, null)
            val formats = (0 until extractor.trackCount).map(extractor::getTrackFormat)
            val containsVideo = formats.any {
                it.stringOrNull(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            }
            return formats.firstOrNull {
                it.stringOrNull(MediaFormat.KEY_MIME) == MIME_MP3
            }?.takeUnless { containsVideo }?.toAudioMetadata()
                ?: if (looksLikeMp3) {
                    error("El archivo seleccionado no contiene audio MP3 válido.")
                } else {
                    null
                }
        } catch (exception: IOException) {
            if (looksLikeMp3) {
                throw IllegalArgumentException("No se pudo leer el MP3 seleccionado.", exception)
            }
            return null
        } catch (exception: IllegalArgumentException) {
            if (looksLikeMp3) throw exception
            return null
        } catch (exception: IllegalStateException) {
            if (looksLikeMp3) {
                throw IllegalArgumentException("No se pudo validar el MP3 seleccionado.", exception)
            }
            return null
        } finally {
            release(extractor)
        }
    }

    fun inspect(file: File): Mp3AudioMetadata {
        require(file.isFile && file.length() > 0) { "El archivo MP3 está vacío o no existe." }
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            val formats = (0 until extractor.trackCount).map(extractor::getTrackFormat)
            require(formats.none {
                it.stringOrNull(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            }) { "El archivo contiene una pista de video, no es un MP3." }
            val format = formats.firstOrNull { it.stringOrNull(MediaFormat.KEY_MIME) == MIME_MP3 }
                ?: error("El archivo no contiene audio MP3 válido.")
            return format.toAudioMetadata()
        } finally {
            release(extractor)
        }
    }

    fun zipMp3(source: File, output: File, entryName: String): File {
        require(source.isFile && source.length() in 1..FileTransferFiles.MAX_FILE_SIZE)
        val safeEntryName = entryName.substringAfterLast('/').substringAfterLast('\\')
        require(safeEntryName.endsWith(".mp3", ignoreCase = true))
        output.parentFile?.let { check(it.exists() || it.mkdirs()) }
        try {
            ZipOutputStream(BufferedOutputStream(FileOutputStream(output))).use { zip ->
                zip.putNextEntry(ZipEntry(safeEntryName))
                FileInputStream(source).use { input -> input.copyTo(zip, BUFFER_SIZE) }
                zip.closeEntry()
            }
            check(output.isFile && output.length() in 1..FileTransferFiles.MAX_FILE_SIZE) {
                "El archivo ZIP supera el límite de 3 GiB o no se pudo crear."
            }
            return output
        } catch (exception: Exception) {
            output.delete()
            throw exception
        }
    }

    fun extractMp3(zipFile: File, output: File): Mp3AudioMetadata {
        require(zipFile.isFile && zipFile.length() > 0) { "El archivo ZIP recibido está vacío." }
        val temporary = File(output.parentFile, "${output.name}.tmp")
        val digest = MessageDigest.getInstance("SHA-256")
        var size = 0L
        try {
            ZipInputStream(BufferedInputStream(FileInputStream(zipFile))).use { zip ->
                val entry = zip.nextEntry ?: error("El archivo ZIP no contiene entradas.")
                require(!entry.isDirectory && isSafeMp3Entry(entry.name)) {
                    "El ZIP no contiene un archivo MP3 seguro."
                }
                BufferedOutputStream(FileOutputStream(temporary)).use { outputStream ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    while (true) {
                        val read = zip.read(buffer)
                        if (read < 0) break
                        size = Math.addExact(size, read.toLong())
                        require(size <= FileTransferFiles.MAX_FILE_SIZE) {
                            "El MP3 descomprimido supera el límite de 3 GiB."
                        }
                        digest.update(buffer, 0, read)
                        outputStream.write(buffer, 0, read)
                    }
                    outputStream.flush()
                }
                zip.closeEntry()
                require(zip.nextEntry == null) { "El ZIP debe contener un solo archivo MP3." }
            }
            require(size > 0) { "El MP3 descomprimido está vacío." }
            check(temporary.renameTo(output)) { "No se pudo guardar el MP3 descomprimido." }
            return inspect(output).copy(
                fileSize = size,
                sha256 = digest.digest().toHex()
            )
        } catch (exception: Exception) {
            temporary.delete()
            output.delete()
            throw exception
        }
    }

    private fun isSafeMp3Entry(name: String): Boolean =
        name.isNotBlank() &&
            '/' !in name &&
            '\\' !in name &&
            name != "." &&
            name != ".." &&
            name.endsWith(".mp3", ignoreCase = true) &&
            name.none { it.isISOControl() }

    private fun MediaFormat.toAudioMetadata(): Mp3AudioMetadata {
        val durationUs = longOrNull(MediaFormat.KEY_DURATION)
            ?: error("El MP3 no contiene una duración válida.")
        require(durationUs > 0) { "El MP3 no contiene una duración válida." }
        return Mp3AudioMetadata(
            durationMs = durationUs / 1_000,
            bitrate = intOrNull(MediaFormat.KEY_BIT_RATE)?.takeIf { it > 0 },
            sampleRate = intOrNull(MediaFormat.KEY_SAMPLE_RATE)?.takeIf { it > 0 },
            channelCount = intOrNull(MediaFormat.KEY_CHANNEL_COUNT)?.takeIf { it > 0 }
        )
    }

    private fun MediaFormat.stringOrNull(key: String): String? =
        if (containsKey(key)) getString(key) else null

    private fun MediaFormat.longOrNull(key: String): Long? =
        if (containsKey(key)) getLong(key) else null

    private fun MediaFormat.intOrNull(key: String): Int? =
        if (containsKey(key)) getInteger(key) else null

    private fun release(extractor: MediaExtractor) {
        try {
            extractor.release()
        } catch (exception: RuntimeException) {
            Log.w(TAG, "No se pudo liberar el lector de metadatos MP3.", exception)
        }
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    private const val MIME_MP3 = "audio/mpeg"
    private const val BUFFER_SIZE = 64 * 1024
    private const val TAG = "Mp3Transfer"
}
