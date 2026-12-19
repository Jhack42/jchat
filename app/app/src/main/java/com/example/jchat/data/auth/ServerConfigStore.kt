package com.example.jchat.data.auth

import android.content.Context
import com.example.jchat.BuildConfig
import java.net.URI

class ServerConfigStore(context: Context) {
    private val preferences = context.applicationContext
        .getSharedPreferences("jchat_server", Context.MODE_PRIVATE)

    fun readUrl(): String {
        val rawUrl = preferences.getString(URL_KEY, null) ?: BuildConfig.JCHAT_BACKEND_URL
        val safeUrl =
            if (!BuildConfig.DEBUG && rawUrl.trim().startsWith("http://", ignoreCase = true)) {
                rawUrl.trim().replaceFirst(Regex("^http://", RegexOption.IGNORE_CASE), "https://")
            } else {
                rawUrl
            }
        return normalizeServerUrl(safeUrl)
    }

    fun saveUrl(value: String): String {
        val normalized = normalizeServerUrl(value)
        val servers = preferences.getStringSet(SERVERS_KEY, emptySet())
            .orEmpty()
            .toMutableSet()
            .apply { add(normalized) }
        preferences.edit()
            .putString(URL_KEY, normalized)
            .putStringSet(SERVERS_KEY, servers)
            .apply()
        return normalized
    }

    fun readUrls(): List<String> = preferences.getStringSet(SERVERS_KEY, emptySet())
        .orEmpty()
        .mapNotNull { value ->
            runCatching { normalizeServerUrl(value) }.getOrNull()
        }
        .distinct()
        .ifEmpty { listOf(readUrl()) }

    fun legacyUrl(): String? = preferences.getString(URL_KEY, null)

    fun selectUrl(value: String): String {
        val normalized = normalizeServerUrl(value)
        preferences.edit().putString(URL_KEY, normalized).apply()
        return normalized
    }

    companion object {
        fun normalizeServerUrl(value: String): String {
            val trimmed = value.trim()
            val productionHttp = !BuildConfig.DEBUG &&
                trimmed.startsWith("http://", ignoreCase = true)
            val safeValue =
                if (productionHttp) {
                    trimmed.replaceFirst(
                        Regex("^http://", RegexOption.IGNORE_CASE),
                        "https://",
                    )
                } else {
                    trimmed
                }
            return serverCandidates(safeValue).first()
        }

        fun serverCandidates(value: String): List<String> {
            val input = value.trim().trimEnd('/')
            require(input.isNotEmpty()) { "Escribe el dominio o la dirección del servidor." }
            require(!input.any(Char::isWhitespace)) { "La dirección no puede contener espacios." }

            val explicitScheme = Regex("^(https?)://", RegexOption.IGNORE_CASE)
                .find(input)
                ?.groupValues
                ?.get(1)
                ?.lowercase()
            require(explicitScheme != null || "://" !in input) {
                "El servidor debe usar HTTP o HTTPS."
            }
            val address = if (explicitScheme == null) input else input.substringAfter("://")
            val schemes =
                if (explicitScheme == "http") {
                    require(BuildConfig.DEBUG) {
                        "HTTP solo está permitido en compilaciones de desarrollo."
                    }
                    listOf("http")
                } else {
                    listOf("https")
                }

            return schemes.map { scheme ->
                val uri = try {
                    URI("$scheme://$address")
                } catch (exception: IllegalArgumentException) {
                    throw IllegalArgumentException("La dirección del servidor no es válida.", exception)
                }
                val hostIsValid =
                    uri.host != null ||
                        (!uri.rawAuthority.isNullOrBlank() &&
                            uri.rawAuthority.contains('_') &&
                            uri.rawUserInfo == null)
                require(hostIsValid && uri.rawUserInfo == null) {
                    "Escribe un dominio válido sin usuario ni contraseña."
                }
                require(uri.rawPath.isNullOrEmpty() || uri.rawPath == "/") {
                    "Escribe solo el dominio, sin rutas adicionales."
                }
                require(uri.rawQuery == null && uri.rawFragment == null) {
                    "La dirección no debe incluir parámetros ni fragmentos."
                }
                require(uri.port in -1..65535 && uri.port != 0) {
                    "El puerto del servidor no es válido."
                }

                "$scheme://${uri.rawAuthority.lowercase()}"
            }
        }

        private const val URL_KEY = "backend_base_url"
        private const val SERVERS_KEY = "backend_base_urls"
    }
}
