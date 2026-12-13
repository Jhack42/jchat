package com.example.jchat.data.auth

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class LinkedDevice(
    val sessionId: String,
    val deviceName: String,
    val deviceType: String,
    val createdAt: String,
    val current: Boolean
)

data class ContactSearchResult(
    val id: Long,
    val username: String,
    val email: String,
    val firstName: String,
    val lastName: String,
    val picture: String?
) {
    val displayName: String
        get() = listOf(firstName, lastName).filter(String::isNotBlank).joinToString(" ")
            .ifBlank { username }
}

data class QrDeviceDetails(val deviceName: String, val expiresAt: Long)
data class GoogleOAuthConfig(val enabled: Boolean, val clientId: String)

object JChatApi {
    suspend fun googleOAuthConfig(serverUrl: String): GoogleOAuthConfig {
        val response = request(serverUrl, "/api/mobile/auth/google/config", "GET")
        return GoogleOAuthConfig(
            enabled = response.optBoolean("enabled", false),
            clientId = response.optString("clientId")
        )
    }

    suspend fun loginWithGoogle(serverUrl: String, idToken: String): String = request(
        serverUrl = serverUrl,
        path = "/api/mobile/auth/google",
        method = "POST",
        body = JSONObject().put("id_token", idToken)
    ).getString("token")

    suspend fun isServerReachable(serverUrl: String): Boolean = try {
        request(
            serverUrl = serverUrl,
            path = "/api/mobile/auth/check",
            method = "GET",
            timeoutMillis = 4_000
        ).has("authenticated")
    } catch (exception: CancellationException) {
        throw exception
    } catch (_: Exception) {
        false
    }

    suspend fun detectServerUrl(address: String): String =
        findReachableServer(address) { candidate ->
            val response = request(
                serverUrl = candidate,
                path = "/api/mobile/auth/check",
                method = "GET",
                timeoutMillis = 4_000
            )
            response.has("authenticated")
        }

    internal suspend fun findReachableServer(
        address: String,
        probe: suspend (String) -> Boolean
    ): String {
        var lastError: Exception? = null
        for (candidate in ServerConfigStore.serverCandidates(address)) {
            try {
                if (!probe(candidate)) {
                    lastError = IllegalStateException(
                        "El servidor no respondió con el estado de autenticación esperado."
                    )
                    continue
                }
                return candidate
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                lastError = exception
            }
        }
        val detail = lastError?.message
            ?.lineSequence()
            ?.firstOrNull()
            ?.takeIf(String::isNotBlank)
            ?.take(180)
            ?: "Comprueba el dominio, el puerto y que el servidor esté activo."
        throw IllegalStateException(
            "No se pudo conectar con el backend por HTTPS ni HTTP. $detail",
            lastError
        )
    }

    suspend fun login(serverUrl: String, email: String, password: String): String = request(
        serverUrl = serverUrl,
        path = "/api/mobile/auth/login",
        method = "POST",
        body = JSONObject().put("email", email).put("password", password)
    ).getString("token")

    suspend fun isSessionActive(serverUrl: String, token: String): Boolean =
        request(serverUrl, "/api/mobile/auth/check", "GET", token = token)
            .optBoolean("authenticated", false)

    suspend fun searchContacts(serverUrl: String, token: String, email: String): List<ContactSearchResult> {
        val encodedEmail = URLEncoder.encode(email.trim(), "UTF-8")
        val response = request(
            serverUrl = serverUrl,
            path = "/api/mobile/contacts/search?email=$encodedEmail",
            method = "GET",
            token = token
        )
        val contacts = response.getJSONArray("contacts")
        return (0 until contacts.length()).map { index ->
            val contact = contacts.getJSONObject(index)
            ContactSearchResult(
                id = contact.getLong("id"),
                username = contact.getString("username"),
                email = contact.getString("email"),
                firstName = contact.optString("firstName"),
                lastName = contact.optString("lastName"),
                picture = contact.optString("picture").takeIf(String::isNotBlank)
            )
        }
    }

    suspend fun linkedDevices(serverUrl: String, token: String): List<LinkedDevice> {
        val response = request(serverUrl, "/api/mobile/auth/linked-devices", "GET", token = token)
        val devices = response.getJSONArray("devices")
        return (0 until devices.length()).map { index ->
            val device = devices.getJSONObject(index)
            LinkedDevice(
                sessionId = device.getString("sessionId"),
                deviceName = device.getString("deviceName"),
                deviceType = device.getString("deviceType"),
                createdAt = device.getString("createdAt"),
                current = device.getBoolean("current")
            )
        }
    }

    suspend fun unlinkDevice(serverUrl: String, token: String, sessionId: String): String {
        return request(
            serverUrl = serverUrl,
            path = "/api/mobile/auth/linked-devices/${URLEncoder.encode(sessionId, "UTF-8")}",
            method = "DELETE",
            token = token
        ).optString("message")
    }

    suspend fun qrDetails(
        serverUrl: String,
        token: String,
        challengeId: String,
        secret: String
    ): QrDeviceDetails {
        val response = request(
            serverUrl = serverUrl,
            path = "/api/mobile/auth/qr/details",
            method = "POST",
            token = token,
            body = JSONObject().put("challengeId", challengeId).put("secret", secret)
        )
        return QrDeviceDetails(
            deviceName = response.getString("deviceName"),
            expiresAt = response.getLong("expiresAt")
        )
    }

    suspend fun approveQr(
        serverUrl: String,
        token: String,
        challengeId: String,
        secret: String
    ): String {
        return request(
            serverUrl = serverUrl,
            path = "/api/mobile/auth/qr/approve",
            method = "POST",
            token = token,
            body = JSONObject().put("challengeId", challengeId).put("secret", secret)
        ).optString("message")
    }

    private suspend fun request(
        serverUrl: String,
        path: String,
        method: String,
        token: String? = null,
        body: JSONObject? = null,
        timeoutMillis: Int = 10_000
    ): JSONObject = withContext(Dispatchers.IO) {
        val connection = (URL("${serverUrl.trimEnd('/')}$path").openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = timeoutMillis
            readTimeout = timeoutMillis
            setRequestProperty("Accept", "application/json")
            token?.let { setRequestProperty("Authorization", "Bearer $it") }
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
        }

        try {
            body?.let { payload ->
                connection.outputStream.bufferedWriter(Charsets.UTF_8).use { it.write(payload.toString()) }
            }
            val statusCode = connection.responseCode
            val stream = if (statusCode in 200..299) connection.inputStream else connection.errorStream
            val responseText = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            val response = try {
                JSONObject(responseText)
            } catch (_: Exception) {
                throw IllegalStateException(
                    responseText.ifBlank { "El servidor devolvió una respuesta inválida ($statusCode)." }
                )
            }
            if (statusCode !in 200..299 || response.optBoolean("success", true).not()) {
                throw IllegalStateException(
                    response.optString("message").ifBlank { "Error del servidor ($statusCode)." }
                )
            }
            response
        } finally {
            connection.disconnect()
        }
    }
}
