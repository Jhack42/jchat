package com.example.jchat.data.update

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest

class ApkDownloader(
    private val httpClient: OkHttpClient = OkHttpClient()
) {
    suspend fun download(
        context: Context,
        release: GithubRelease,
        onProgress: (Float) -> Unit = {}
    ): File = withContext(Dispatchers.IO) {
        val expectedDigest = release.sha256
            ?: throw IOException("GitHub no publicó el SHA-256 del APK; no se instalará.")
        val request = Request.Builder()
            .url(release.apkUrl)
            .header("User-Agent", "JChat-Android")
            .build()
        val directory = File(context.cacheDir, "app-updates")
        if (!directory.exists() && !directory.mkdirs()) {
            throw IOException("No se pudo preparar el almacenamiento temporal de la actualización.")
        }
        val temporaryFile = File(directory, "jchat-update.apk.part")
        val verifiedFile = File(directory, "jchat-update.apk")

        try {
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException("No se pudo descargar el APK (HTTP ${response.code}).")
                }
                val body = response.body ?: throw IOException("La descarga del APK llegó vacía.")
                val totalBytes = body.contentLength()
                if (totalBytes > MAX_APK_BYTES) {
                    throw IOException("El APK supera el tamaño máximo permitido.")
                }
                val digest = MessageDigest.getInstance("SHA-256")
                var downloadedBytes = 0L
                body.byteStream().use { input ->
                    temporaryFile.outputStream().buffered().use { output ->
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            downloadedBytes += count
                            if (downloadedBytes > MAX_APK_BYTES) {
                                throw IOException("El APK supera el tamaño máximo permitido.")
                            }
                            digest.update(buffer, 0, count)
                            output.write(buffer, 0, count)
                            if (totalBytes > 0) {
                                onProgress((downloadedBytes.toFloat() / totalBytes).coerceIn(0f, 1f))
                            }
                        }
                    }
                }
                val actualDigest = digest.digest().joinToString("") {
                    "%02x".format(it.toInt() and 0xff)
                }
                if (!actualDigest.equals(expectedDigest, ignoreCase = true)) {
                    throw IOException("La verificación SHA-256 del APK falló.")
                }
                if (verifiedFile.exists() && !verifiedFile.delete()) {
                    throw IOException("No se pudo reemplazar el APK temporal anterior.")
                }
                if (!temporaryFile.renameTo(verifiedFile)) {
                    throw IOException("No se pudo guardar el APK verificado.")
                }
            }
            verifiedFile
        } catch (exception: Exception) {
            temporaryFile.delete()
            throw exception
        }
    }

    private companion object {
        const val MAX_APK_BYTES = 500L * 1024 * 1024
    }
}
