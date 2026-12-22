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

data class AccountProfile(
    val userId: String,
    val email: String,
    val username: String,
    val firstName: String,
    val lastName: String,
    val picture: String? = null
) {
    val displayName: String
        get() = username.takeIf(String::isNotBlank)?.let { "~ $it" } ?: email
}

data class MobileAccountSession(val profile: AccountProfile, val token: String)

data class MobileRegistrationResult(
    val message: String,
    val accountStatus: String?,
    val notificationTitle: String?,
    val emailSent: Boolean?,
    val emailStatus: String?
)

data class SavedAccount(
    val id: String,
    val serverUrl: String,
    val userId: String,
    val email: String,
    val username: String,
    val firstName: String,
    val lastName: String,
    val picture: String? = null
) {
    val displayName: String
        get() = username.takeIf(String::isNotBlank)?.let { "~ $it" }
            ?: email.ifBlank { "Cuenta guardada" }
}

data class ContactSearchResult(
    val id: Long,
    val username: String,
    val email: String,
    val firstName: String,
    val lastName: String,
    val picture: String?
) {
    val displayName: String
        get() = username.takeIf(String::isNotBlank)?.let { "~ $it" } ?: email
}

data class QrDeviceDetails(val deviceName: String, val expiresAt: Long)
data class GoogleOAuthConfig(val enabled: Boolean, val clientId: String)

data class RemoteIdentityStatus(
    val configured: Boolean,
    val userId: String?,
    val sessionId: String?,
    val identityId: String?,
    val identityRef: String?,
    val status: String?,
    val sessionDeviceId: String?
)

data class RemoteIdentityDevice(
    val deviceId: String,
    val signingPublicKey: String,
    val status: String,
    val name: String,
    val type: String = "UNKNOWN"
)

data class PendingDeviceAuthorization(
    val requestId: String,
    val nonce: String,
    val signingPublicKey: String,
    val encryptionPublicKey: String?,
    val deviceName: String,
    val deviceType: String,
    val requesterProof: String,
    val expiresAt: Long
)

data class DeviceAuthorizationChallenge(
    val requestId: String,
    val nonce: String,
    val expiresAt: Long
)

data class RealtimeRoute(
    val identityId: String,
    val identityRef: String,
    val deviceId: String,
    val deviceName: String,
    val activeDevices: List<RemoteIdentityDevice> = emptyList()
)

data class RealtimeMessagePolicy(
    val mode: String,
    val messageTtlSeconds: Long,
    val maxMessagesPerRecipient: Int,
    val maxBytesPerRecipient: Int,
    val maxBytesGlobal: Int,
    val cleanupIntervalSeconds: Long
)

data class RemoteRecoveryKeyStatus(
    val configured: Boolean,
    val status: String,
    val keyId: String?,
    val publicKey: String?,
    val protocolVersion: Int?,
    val registeredAt: String?,
    val revokedAt: String?
)

data class IdentityBootstrapResult(
    val identityId: String,
    val identityRef: String,
    val deviceId: String,
    val accessToken: String
)

class JChatApiException(
    val statusCode: Int,
    val responseBody: String,
    message: String,
    val method: String,
    val path: String,
    val responseContentType: String? = null
) : IllegalStateException(message)

private const val API_PREFIX = "/api/"
private const val NGINX_BACKEND_PREFIX = "/bak"

object JChatApi {
    suspend fun googleOAuthConfig(serverUrl: String): GoogleOAuthConfig {
        val response = request(serverUrl, "/api/mobile/auth/google/config", "GET")
        return GoogleOAuthConfig(
            enabled = response.optBoolean("enabled", false),
            clientId = response.optString("clientId")
        )
    }

    suspend fun loginWithGoogle(serverUrl: String, idToken: String): MobileAccountSession =
        parseAccountSession(
            request(
                serverUrl = serverUrl,
                path = "/api/mobile/auth/google",
                method = "POST",
                body = JSONObject().put("id_token", idToken)
            )
        )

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
            "No se pudo conectar con el backend por HTTPS. HTTP no está permitido en producción. $detail",
            lastError
        )
    }

    suspend fun login(serverUrl: String, email: String, password: String): MobileAccountSession =
        parseAccountSession(
            request(
                serverUrl = serverUrl,
                path = "/api/mobile/auth/login",
                method = "POST",
                body = JSONObject().put("email", email).put("password", password)
            )
        )

    suspend fun register(
        serverUrl: String,
        username: String,
        email: String,
        password: String,
        terms: Boolean
    ): MobileRegistrationResult {
        val response = request(
            serverUrl = serverUrl,
            path = "/api/mobile/auth/register",
            method = "POST",
            body = JSONObject()
                .put("username", username)
                .put("email", email)
                .put("password", password)
                .put("terms", terms),
            timeoutMillis = 130_000,
            frontendOrigin = serverUrl
        )
        return MobileRegistrationResult(
            message = response.optString("message").ifBlank {
                "Registro procesado. Revisa el estado del correo de verificación."
            },
            accountStatus = response.optString("accountStatus").takeIf(String::isNotBlank),
            notificationTitle = response.optString("notificationTitle").takeIf(String::isNotBlank),
            emailSent = response.opt("emailSent") as? Boolean,
            emailStatus = response.optString("emailStatus").takeIf(String::isNotBlank)
        )
    }

    suspend fun verifyEmail(serverUrl: String, token: String): String =
        request(
            serverUrl = serverUrl,
            path = "/api/mobile/auth/verify-email",
            method = "POST",
            body = JSONObject().put("token", token)
        ).optString("message").ifBlank {
            "El correo electrónico fue verificado."
        }

    suspend fun currentAccount(serverUrl: String, token: String): AccountProfile? {
        val response = request(serverUrl, "/api/mobile/auth/check", "GET", token = token)
        if (!response.optBoolean("authenticated", false)) return null
        return parseAccountProfile(response.optJSONObject("user")
            ?: throw IllegalStateException("El servidor no devolvió los datos de la cuenta."))
    }

    suspend fun updateUsername(
        serverUrl: String,
        token: String,
        username: String
    ): AccountProfile {
        val response = request(
            serverUrl = serverUrl,
            path = "/api/mobile/auth/username",
            method = "PUT",
            token = token,
            body = JSONObject().put("username", username.trim())
        )
        return parseAccountProfile(
            response.optJSONObject("user")
                ?: throw IllegalStateException("El servidor no devolvió el perfil actualizado.")
        )
    }

    private fun parseAccountSession(response: JSONObject): MobileAccountSession {
        val token = response.optString("token").takeIf(String::isNotBlank)
            ?: throw IllegalStateException("El servidor no devolvió el token de sesión.")
        val user = response.optJSONObject("user")
            ?: throw IllegalStateException("El servidor no devolvió los datos de la cuenta.")
        return MobileAccountSession(parseAccountProfile(user), token)
    }

    private fun parseAccountProfile(user: JSONObject): AccountProfile {
        val userId = user.optString("id").takeIf(String::isNotBlank)
            ?: throw IllegalStateException("El servidor no devolvió el identificador de la cuenta.")
        return AccountProfile(
            userId = userId,
            email = user.optString("correo"),
            username = user.optString("nombreUsuario"),
            firstName = user.optString("nombre"),
            lastName = user.optString("apellido"),
            picture = user.optString("picture").takeIf {
                it.isNotBlank() && it != "null"
            }
        )
    }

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

    suspend fun currentIdentity(serverUrl: String, token: String): RemoteIdentityStatus {
        val response = request(serverUrl, "/api/identities/current", "GET", token = token)
        return RemoteIdentityStatus(
            configured = response.optBoolean("configured", false),
            userId = response.optString("userId").takeIf(String::isNotBlank),
            sessionId = response.optString("sessionId").takeIf(String::isNotBlank),
            identityId = response.optString("identityId").takeIf(String::isNotBlank),
            identityRef = response.optString("identityRef").takeIf(String::isNotBlank),
            status = response.optString("status").takeIf(String::isNotBlank),
            sessionDeviceId = response.optString("sessionDeviceId")
                .takeIf { it.isNotBlank() && it != "null" }
        )
    }

    suspend fun serverId(serverUrl: String, token: String): String =
        request(serverUrl, "/api/identities/server", "GET", token = token)
            .getString("serverId")

    suspend fun realtimeAccessToken(
        serverUrl: String,
        token: String,
        deviceId: String
    ): String = request(
        serverUrl = serverUrl,
        path = "/api/identities/devices/${URLEncoder.encode(deviceId, "UTF-8")}/realtime-token",
        method = "POST",
        token = token,
        body = JSONObject()
    ).getString("accessToken")

    suspend fun identityDevices(serverUrl: String, token: String): List<RemoteIdentityDevice> {
        val response = request(serverUrl, "/api/identities/devices/authorized", "GET", token = token)
        val devices = response.getJSONArray("devices")
        return (0 until devices.length()).map { index ->
            val device = devices.getJSONObject(index)
            RemoteIdentityDevice(
                deviceId = device.getString("deviceId"),
                signingPublicKey = device.getString("signingPublicKey"),
                status = device.getString("status"),
                name = device.optString("name"),
                type = device.optString("type", "UNKNOWN")
            )
        }
    }

    suspend fun requestDeviceAuthorization(
            serverUrl: String,
            token: String,
            signingPublicKey: ByteArray,
            encryptionPublicKey: ByteArray?,
            deviceName: String
        ): DeviceAuthorizationChallenge {
            val response = request(
                serverUrl = serverUrl,
                path = "/api/identities/devices/requests",
                method = "POST",
                token = token,
                body = JSONObject()
                    .put("deviceSigningPublicKey", IdentityProtocol.encode(signingPublicKey))
                    .put("deviceEncryptionPublicKey", encryptionPublicKey?.let(IdentityProtocol::encode))
                    .put("deviceName", deviceName)
                    .put("deviceType", "ANDROID")
            )
            return DeviceAuthorizationChallenge(
                requestId = response.getString("requestId"),
                nonce = response.getString("nonce"),
                expiresAt = response.getLong("expiresAt")
            )
    }

    suspend fun proveDeviceAuthorization(
            serverUrl: String,
            token: String,
            requestId: String,
            requesterProof: ByteArray
        ) {
            request(
                serverUrl = serverUrl,
                path = "/api/identities/devices/requests/$requestId/proof",
                method = "POST",
                token = token,
                body = JSONObject().put("requesterProof", IdentityProtocol.encode(requesterProof)),
                allowEmptyResponse = true
            )
    }

    suspend fun pendingDeviceAuthorizations(
            serverUrl: String,
            token: String
        ): List<PendingDeviceAuthorization> {
            val response = request(
                serverUrl = serverUrl,
                path = "/api/identities/devices/requests",
                method = "GET",
                token = token
            )
            return response.optJSONArray("requests")?.let { requests ->
                (0 until requests.length()).map { index ->
                    val item = requests.getJSONObject(index)
                    PendingDeviceAuthorization(
                        requestId = item.getString("requestId"),
                        nonce = item.getString("nonce"),
                        signingPublicKey = item.getString("deviceSigningPublicKey"),
                        encryptionPublicKey = item.optString("deviceEncryptionPublicKey")
                            .takeIf(String::isNotBlank),
                        deviceName = item.optString("deviceName"),
                        deviceType = item.optString("deviceType"),
                        requesterProof = item.getString("requesterProof"),
                        expiresAt = item.getLong("expiresAt")
                    )
                }
            }.orEmpty()
    }

    suspend fun approveDeviceAuthorization(
            serverUrl: String,
            token: String,
            requestId: String,
            approvingDeviceId: String,
            approvalSignature: ByteArray
        ) {
            request(
                serverUrl = serverUrl,
                path = "/api/identities/devices/requests/$requestId/approve",
                method = "POST",
                token = token,
                body = JSONObject()
                    .put("approvingDeviceId", approvingDeviceId)
                    .put("approvalSignature", IdentityProtocol.encode(approvalSignature))
            )
    }

    suspend fun realtimeRoute(serverUrl: String, token: String, userId: String): RealtimeRoute {
            val response = request(
                serverUrl = serverUrl,
                path = "/api/identities/realtime-route/${URLEncoder.encode(userId, "UTF-8")}",
                method = "GET",
                token = token
            )
            return RealtimeRoute(
                identityId = response.getString("identityId"),
                identityRef = response.getString("identityRef"),
                deviceId = response.getString("deviceId"),
                deviceName = response.optString("deviceName"),
                activeDevices = response.optJSONArray("activeDevices")?.let { devices ->
                    (0 until devices.length()).map { index ->
                        val device = devices.getJSONObject(index)
                        RemoteIdentityDevice(
                            deviceId = device.getString("deviceId"),
                            signingPublicKey = device.getString("signingPublicKey"),
                            status = "ACTIVE",
                            name = device.optString("deviceName")
                        )
                    }
                }.orEmpty()
            )
    }

    suspend fun realtimeMessagePolicy(
        serverUrl: String,
        token: String
    ): RealtimeMessagePolicy {
        val response = request(
            serverUrl = serverUrl,
            path = "/api/realtime/message-policy",
            method = "GET",
            token = token
        )
        val mode = response.getString("mode")
        require(mode == "NONE" || mode == "RAM") {
            "El servidor devolvió una modalidad de persistencia no compatible."
        }
        return RealtimeMessagePolicy(
            mode = mode,
            messageTtlSeconds = response.getLong("messageTtlSeconds"),
            maxMessagesPerRecipient = response.getInt("maxMessagesPerRecipient"),
            maxBytesPerRecipient = response.getInt("maxBytesPerRecipient"),
            maxBytesGlobal = response.getInt("maxBytesGlobal"),
            cleanupIntervalSeconds = response.getLong("cleanupIntervalSeconds")
        )
    }

    suspend fun registerPushToken(
        serverUrl: String,
        token: String,
        fcmToken: String
    ) {
        request(
            serverUrl = serverUrl,
            path = "/api/mobile/push/register",
            method = "POST",
            token = token,
            body = JSONObject().put("token", fcmToken),
            allowEmptyResponse = true
        )
    }

    suspend fun revokePushToken(serverUrl: String, token: String) {
        request(
            serverUrl = serverUrl,
            path = "/api/mobile/push/register",
            method = "DELETE",
            token = token,
            allowEmptyResponse = true
        )
    }

    suspend fun bootstrapIdentity(
        serverUrl: String,
        token: String,
        userId: String,
        identityPublicKey: ByteArray,
        identityPrivateSeed: ByteArray,
        devicePublicKey: ByteArray,
        devicePrivateSeed: ByteArray,
        displayName: String,
        deviceName: String
    ): IdentityBootstrapResult {
        val identityPublicKeyEncoded = IdentityProtocol.encode(identityPublicKey)
        val devicePublicKeyEncoded = IdentityProtocol.encode(devicePublicKey)
        val challenge = request(
            serverUrl = serverUrl,
            path = "/api/identities/bootstrap-challenges",
            method = "POST",
            token = token,
            body = JSONObject()
                .put("identityPublicKey", identityPublicKeyEncoded)
                .put("deviceSigningPublicKey", devicePublicKeyEncoded)
        )
        val challengeId = challenge.getString("challengeId")
        val identityId = challenge.getString("identityId")
        val deviceId = challenge.getString("deviceId")
        val nonce = challenge.getString("nonce")
        val serverId = challenge.getString("serverId")
        val expiresAt = challenge.getLong("expiresAt")
        val expectedIdentityRef = IdentityRef.fromPublicKey(identityPublicKey)
        check(challenge.getString("identityPublicKey") == identityPublicKeyEncoded &&
            challenge.getString("deviceSigningPublicKey") == devicePublicKeyEncoded &&
            challenge.getString("identityRef") == expectedIdentityRef) {
            "El servidor devolvió claves distintas a las solicitadas."
        }
        val message = IdentityProtocol.identityBootstrapMessage(
            userId = userId,
            identityId = identityId,
            challengeId = challengeId,
            nonce = nonce,
            identityPublicKey = identityPublicKey,
            devicePublicKey = devicePublicKey,
            deviceId = deviceId,
            deviceEncryptionPublicKey = null,
            serverId = serverId,
            expiresAt = expiresAt
        )
        val identityProof = IdentityKeyService.sign(identityPrivateSeed, message)
        val deviceProof = IdentityKeyService.sign(devicePrivateSeed, message)
        val response = request(
            serverUrl = serverUrl,
            path = "/api/identities/bootstrap",
            method = "POST",
            token = token,
            body = JSONObject()
                .put("challengeId", challengeId)
                .put("nonce", nonce)
                .put("identityPublicKey", identityPublicKeyEncoded)
                .put("identityProof", IdentityProtocol.encode(identityProof))
                .put("deviceSigningPublicKey", devicePublicKeyEncoded)
                .put("deviceProof", IdentityProtocol.encode(deviceProof))
                .put("deviceEncryptionPublicKey", "")
                .put("displayName", displayName)
                .put("deviceName", deviceName)
                .put("deviceType", "ANDROID")
        )
        val returnedIdentityRef = response.getString("identityRef")
        check(returnedIdentityRef == expectedIdentityRef) {
            "El servidor devolvió una referencia de identidad distinta."
        }
        return IdentityBootstrapResult(
            identityId = response.getString("identityId"),
            identityRef = returnedIdentityRef,
            deviceId = response.getString("deviceId"),
            accessToken = response.getString("accessToken")
        )
    }

    suspend fun recoveryKeyStatus(serverUrl: String, token: String): RemoteRecoveryKeyStatus {
        val response = request(serverUrl, "/api/identities/recovery-key", "GET", token = token)
        return RemoteRecoveryKeyStatus(
            configured = response.optBoolean("configured", false),
            status = response.optString("status"),
            keyId = response.optString("keyId").takeIf(String::isNotBlank),
            publicKey = response.optString("publicKey").takeIf(String::isNotBlank),
            protocolVersion = if (response.isNull("protocolVersion")) null
            else response.optInt("protocolVersion"),
            registeredAt = response.optString("registeredAt").takeIf(String::isNotBlank),
            revokedAt = response.optString("revokedAt").takeIf(String::isNotBlank)
        )
    }

    suspend fun requestRecoveryKeyChallenge(
        serverUrl: String,
        token: String,
        recoveryPublicKey: ByteArray
    ): RecoveryRegistrationChallenge {
        val response = request(
            serverUrl = serverUrl,
            path = "/api/identities/recovery-key/registration-challenges",
            method = "POST",
            token = token,
            body = JSONObject().put("recoveryPublicKey", IdentityProtocol.encode(recoveryPublicKey))
        )
        return recoveryChallenge(response)
    }

    suspend fun confirmRecoveryKey(
        serverUrl: String,
        token: String,
        challengeId: String,
        nonce: String,
        identitySignature: ByteArray,
        deviceSignature: ByteArray,
        recoverySignature: ByteArray
    ): RemoteRecoveryKeyStatus {
        val response = request(
            serverUrl = serverUrl,
            path = "/api/identities/recovery-key/confirm",
            method = "POST",
            token = token,
            body = JSONObject()
                .put("challengeId", challengeId)
                .put("nonce", nonce)
                .put("identitySignature", IdentityProtocol.encode(identitySignature))
                .put("deviceSignature", IdentityProtocol.encode(deviceSignature))
                .put("recoverySignature", IdentityProtocol.encode(recoverySignature))
        )
        return recoveryStatus(response)
    }

    suspend fun requestSessionDeviceBinding(
        serverUrl: String,
        token: String,
        deviceId: String
    ): SessionBindingChallenge {
        val response = request(
            serverUrl = serverUrl,
            path = "/api/identities/sessions/device-bind-challenges",
            method = "POST",
            token = token,
            body = JSONObject().put("deviceId", deviceId)
        )
        return SessionBindingChallenge(
            challengeId = response.getString("challengeId"),
            userId = response.getString("userId"),
            sessionId = response.getString("sessionId"),
            identityId = response.getString("identityId"),
            identityRef = response.getString("identityRef"),
            deviceId = response.getString("deviceId"),
            serverId = response.getString("serverId"),
            expiresAt = response.getLong("expiresAt"),
            nonce = response.getString("nonce")
        )
    }

    suspend fun confirmSessionDeviceBinding(
        serverUrl: String,
        token: String,
        challenge: SessionBindingChallenge,
        identitySignature: ByteArray,
        deviceSignature: ByteArray
    ): String {
        val response = request(
            serverUrl = serverUrl,
            path = "/api/identities/sessions/device-bind",
            method = "POST",
            token = token,
            body = JSONObject()
                .put("challengeId", challenge.challengeId)
                .put("nonce", challenge.nonce)
                .put("identitySignature", IdentityProtocol.encode(identitySignature))
                .put("deviceSignature", IdentityProtocol.encode(deviceSignature))
        )
        return response.getString("accessToken")
    }

    suspend fun requestRecoveryKeyRevocation(
        serverUrl: String,
        token: String
    ): RecoveryRegistrationChallenge {
        val response = request(
            serverUrl = serverUrl,
            path = "/api/identities/recovery-key/revocation-challenges",
            method = "POST",
            token = token
        )
        return recoveryChallenge(response)
    }

    suspend fun revokeRecoveryKey(
        serverUrl: String,
        token: String,
        challenge: RecoveryRegistrationChallenge,
        identitySignature: ByteArray,
        deviceSignature: ByteArray
    ): RemoteRecoveryKeyStatus {
        val response = request(
            serverUrl = serverUrl,
            path = "/api/identities/recovery-key/revoke",
            method = "POST",
            token = token,
            body = JSONObject()
                .put("challengeId", challenge.challengeId)
                .put("nonce", challenge.nonce)
                .put("identitySignature", IdentityProtocol.encode(identitySignature))
                .put("deviceSignature", IdentityProtocol.encode(deviceSignature))
        )
        return recoveryStatus(response)
    }

    private fun recoveryChallenge(response: JSONObject): RecoveryRegistrationChallenge =
        RecoveryRegistrationChallenge(
            challengeId = response.getString("challengeId"),
            operation = response.getString("operation"),
            userId = response.getString("userId"),
            sessionId = response.getString("sessionId"),
            identityId = response.getString("identityId"),
            identityRef = response.getString("identityRef"),
            deviceId = response.getString("deviceId"),
            serverId = response.getString("serverId"),
            expiresAt = response.getLong("expiresAt"),
            nonce = response.getString("nonce"),
            recoveryKeyId = response.getString("recoveryKeyId"),
            recoveryPublicKey = response.getString("recoveryPublicKey")
        )

    private fun recoveryStatus(response: JSONObject): RemoteRecoveryKeyStatus =
        RemoteRecoveryKeyStatus(
            configured = response.optBoolean("configured", false),
            status = response.optString("status"),
            keyId = response.optString("keyId").takeIf(String::isNotBlank),
            publicKey = response.optString("publicKey").takeIf(String::isNotBlank),
            protocolVersion = if (response.isNull("protocolVersion")) null
            else response.optInt("protocolVersion"),
            registeredAt = response.optString("registeredAt").takeIf(String::isNotBlank),
            revokedAt = response.optString("revokedAt").takeIf(String::isNotBlank)
        )

    suspend fun unlinkDevice(serverUrl: String, token: String, sessionId: String): JSONObject {
        return request(
            serverUrl = serverUrl,
            path = "/api/mobile/auth/linked-devices/${URLEncoder.encode(sessionId, "UTF-8")}",
            method = "DELETE",
            token = token
        )
    }

    suspend fun revocationStatus(serverUrl: String, token: String, sessionId: String): JSONObject {
        return request(
            serverUrl = serverUrl,
            path = "/api/mobile/auth/linked-devices/${URLEncoder.encode(sessionId, "UTF-8")}/revocation-status",
            method = "GET",
            token = token
        )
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

    suspend fun rejectQr(
        serverUrl: String,
        token: String,
        challengeId: String,
        secret: String
    ): String {
        return request(
            serverUrl = serverUrl,
            path = "/api/mobile/auth/qr/reject",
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
        timeoutMillis: Int = 10_000,
        allowEmptyResponse: Boolean = false,
        frontendOrigin: String? = null
    ): JSONObject = withContext(Dispatchers.IO) {
        val normalizedServerUrl = ServerConfigStore.normalizeServerUrl(serverUrl)
        val requestPath = if (path.startsWith(API_PREFIX)) {
            NGINX_BACKEND_PREFIX + path
        } else {
            path
        }
        val connection =
            (URL("${normalizedServerUrl.trimEnd('/')}$requestPath").openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = timeoutMillis
                readTimeout = timeoutMillis
                setRequestProperty("Accept", "application/json")
                token?.let { setRequestProperty("Authorization", "Bearer $it") }
                frontendOrigin?.let { setRequestProperty("X-Frontend-Origin", it) }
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
            val responseContentType = connection.contentType
            val stream = if (statusCode in 200..299) connection.inputStream else connection.errorStream
            val responseText = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (allowEmptyResponse && statusCode in 200..299 && responseText.isBlank()) {
                return@withContext JSONObject()
            }
            val response = try {
                JSONObject(responseText)
            } catch (_: Exception) {
                if (statusCode !in 200..299) {
                    throw JChatApiException(
                        statusCode = statusCode,
                        responseBody = responseText,
                        message = responseText.errorMessageFor(statusCode, responseContentType),
                        method = method,
                        path = requestPath,
                        responseContentType = responseContentType
                    )
                }
                throw IllegalStateException(
                    responseText.ifBlank { "El servidor devolvió una respuesta inválida ($statusCode)." }
                )
            }
            if (statusCode !in 200..299 || response.optBoolean("success", true).not()) {
                throw JChatApiException(
                    statusCode = statusCode,
                    responseBody = responseText,
                    message = response.optString("message").ifBlank {
                        "Error del servidor ($statusCode)."
                    },
                    method = method,
                    path = requestPath,
                    responseContentType = responseContentType
                )
            }
            response
        } finally {
            connection.disconnect()
        }
    }

    private fun String.errorMessageFor(statusCode: Int, contentType: String?): String {
        val trimmed = trimStart()
        val isHtml = contentType?.contains("text/html", ignoreCase = true) == true ||
            trimmed.startsWith("<!DOCTYPE html", ignoreCase = true) ||
            trimmed.startsWith("<html", ignoreCase = true)
        if (isHtml) {
            return "El servidor devolvió una página HTML en lugar de JSON (HTTP $statusCode)."
        }
        return lineSequence().firstOrNull()?.take(240)?.ifBlank {
            "Respuesta inválida del servidor ($statusCode)."
        } ?: "Respuesta inválida del servidor ($statusCode)."
    }
}
