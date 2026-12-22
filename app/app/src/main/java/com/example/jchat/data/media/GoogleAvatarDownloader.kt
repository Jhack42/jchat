package com.example.jchat.data.media

import java.net.HttpURLConnection
import java.net.URL

object GoogleAvatarDownloader {
    fun download(url: String): ByteArray {
        var current = URL(url)
        repeat(MAX_REDIRECTS + 1) { redirect ->
            validateUrl(current)
            val connection = current.openConnection() as HttpURLConnection
            connection.connectTimeout = CONNECT_TIMEOUT_MILLIS
            connection.readTimeout = READ_TIMEOUT_MILLIS
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Accept", "image/*")
            try {
                when (val status = connection.responseCode) {
                    HttpURLConnection.HTTP_MOVED_PERM,
                    HttpURLConnection.HTTP_MOVED_TEMP,
                    HTTP_TEMPORARY_REDIRECT,
                    HTTP_PERMANENT_REDIRECT -> {
                        check(redirect < MAX_REDIRECTS) {
                            "La URL de Google redirigió demasiadas veces."
                        }
                        val location = connection.getHeaderField("Location")
                            ?: error("Google no indicó el destino de redirección.")
                        current = URL(current, location)
                    }
                    HttpURLConnection.HTTP_OK -> {
                        val contentType = connection.contentType
                            ?.substringBefore(';')
                            ?.trim()
                            ?.lowercase()
                        require(contentType?.startsWith("image/") == true) {
                            "La URL de Google no devolvió una imagen."
                        }
                        val contentLength = connection.contentLengthLong
                        require(contentLength <= MAX_IMAGE_BYTES) {
                            "La imagen de Google supera el tamaño máximo permitido."
                        }
                        return connection.inputStream.use { input ->
                            val output = java.io.ByteArrayOutputStream()
                            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                            var total = 0L
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                total += count
                                require(total <= MAX_IMAGE_BYTES) {
                                    "La imagen de Google supera el tamaño máximo permitido."
                                }
                                output.write(buffer, 0, count)
                            }
                            require(total > 0) { "Google devolvió una imagen vacía." }
                            output.toByteArray()
                        }
                    }
                    else -> error("No se pudo descargar la foto de Google (HTTP $status).")
                }
            } finally {
                connection.disconnect()
            }
        }
        error("No se pudo descargar la foto de Google.")
    }

    internal fun validateUrl(url: URL) {
        val host = url.host.lowercase()
        require(
            url.protocol.equals("https", ignoreCase = true) &&
                (url.port == -1 || url.port == 443) &&
                url.userInfo == null &&
                (host == GOOGLE_AVATAR_HOST || host.endsWith(".$GOOGLE_AVATAR_HOST"))
        ) { "La foto de perfil debe provenir de una URL HTTPS de Google." }
    }

    private const val GOOGLE_AVATAR_HOST = "googleusercontent.com"
    private const val MAX_IMAGE_BYTES = 3 * 1024 * 1024L
    private const val MAX_REDIRECTS = 3
    private const val CONNECT_TIMEOUT_MILLIS = 10_000
    private const val READ_TIMEOUT_MILLIS = 10_000
    private const val HTTP_TEMPORARY_REDIRECT = 307
    private const val HTTP_PERMANENT_REDIRECT = 308
}
