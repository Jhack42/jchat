package com.example.jchat.data.auth

import java.nio.charset.StandardCharsets
import java.util.Base64

data class RecoveryRegistrationChallenge(
    val challengeId: String,
    val operation: String,
    val userId: String,
    val sessionId: String,
    val identityId: String,
    val identityRef: String,
    val deviceId: String,
    val serverId: String,
    val expiresAt: Long,
    val nonce: String,
    val recoveryKeyId: String,
    val recoveryPublicKey: String
)

data class SessionBindingChallenge(
    val challengeId: String,
    val userId: String,
    val sessionId: String,
    val identityId: String,
    val identityRef: String,
    val deviceId: String,
    val serverId: String,
    val expiresAt: Long,
    val nonce: String
)

object IdentityProtocol {
    private const val RECOVERY_PROOF_DOMAIN = "JCHAT:RECOVERY:PROOF:V1\u0000"
    private const val RECOVERY_AUTHORIZATION_DOMAIN =
        "JCHAT:IDENTITY:RECOVERY-KEY-AUTHORIZATION:V1\u0000"
    private const val RECOVERY_DEVICE_DOMAIN = "JCHAT:DEVICE:RECOVERY-KEY-REGISTRATION:V1\u0000"
    private const val SESSION_IDENTITY_DOMAIN = "JCHAT:IDENTITY:REST-SESSION-BIND:V1\u0000"
    private const val SESSION_DEVICE_DOMAIN = "JCHAT:DEVICE:REST-SESSION-BIND:V1\u0000"

    fun identityBootstrapMessage(
        userId: String,
        identityId: String,
        challengeId: String,
        nonce: String,
        identityPublicKey: ByteArray,
        devicePublicKey: ByteArray,
        deviceId: String,
        deviceEncryptionPublicKey: ByteArray?,
        serverId: String,
        expiresAt: Long
    ): ByteArray {
        require(userId.matches(Regex("[0-9]+"))) { "El usuario no tiene un identificador canónico." }
        val identityPublicKeyEncoded = encode(identityPublicKey)
        val devicePublicKeyEncoded = encode(devicePublicKey)
        val encryptionPublicKeyEncoded = deviceEncryptionPublicKey?.let(::encode).orEmpty()
        return (
            "JCHAT_IDENTITY_BOOTSTRAP_V2\n" +
                "user_id=$userId\n" +
                "identity_id=${canonical(identityId)}\n" +
                "challenge_id=${canonical(challengeId)}\n" +
                "nonce=${canonical(nonce)}\n" +
                "identity_public_key=$identityPublicKeyEncoded\n" +
                "device_public_key=$devicePublicKeyEncoded\n" +
                "device_id=${canonical(deviceId)}\n" +
                "device_encryption_public_key=$encryptionPublicKeyEncoded\n" +
                "server_id=${canonical(serverId)}\n" +
                "expires_at=$expiresAt\n"
            ).toByteArray(StandardCharsets.UTF_8)
    }

    fun recoveryRegistrationContext(challenge: RecoveryRegistrationChallenge): ByteArray {
        require(challenge.operation == "REGISTER_RECOVERY_KEY" ||
            challenge.operation == "REVOKE_RECOVERY_KEY") {
            "La operación del desafío no es válida."
        }
        IdentityRef.validate(challenge.identityRef)
        decodeCanonicalBase64Url(challenge.nonce, expectedBytes = 32)
        val publicKey = decodeCanonicalBase64Url(challenge.recoveryPublicKey, expectedBytes = 32)
        val canonicalPublicKey = encode(publicKey)
        require(canonicalPublicKey == challenge.recoveryPublicKey) {
            "La clave pública de recuperación no tiene una codificación canónica."
        }
        require(challenge.expiresAt > 0) { "La expiración del desafío no es válida." }
        return (
            "JCHAT_IDENTITY_CHALLENGE_V1\n" +
                "operation=${canonical(challenge.operation)}\n" +
                "challenge_id=${canonical(challenge.challengeId)}\n" +
                "user_id=${canonical(challenge.userId)}\n" +
                "session_id=${canonical(challenge.sessionId)}\n" +
                "identity_ref=${canonical(challenge.identityRef)}\n" +
                "identity_id=${canonical(challenge.identityId)}\n" +
                "device_id=${canonical(challenge.deviceId)}\n" +
                "server_id=${canonical(challenge.serverId)}\n" +
                "expires_at=${challenge.expiresAt}\n" +
                "nonce=${canonical(challenge.nonce)}\n" +
                "recovery_key_id=${canonical(challenge.recoveryKeyId)}\n" +
                "recovery_public_key=${canonical(challenge.recoveryPublicKey)}\n"
            ).toByteArray(StandardCharsets.UTF_8)
    }

    fun recoveryProofMessage(challenge: RecoveryRegistrationChallenge): ByteArray =
        domainMessage(RECOVERY_PROOF_DOMAIN, recoveryRegistrationContext(challenge))

    fun recoveryAuthorizationMessage(challenge: RecoveryRegistrationChallenge): ByteArray =
        domainMessage(RECOVERY_AUTHORIZATION_DOMAIN, recoveryRegistrationContext(challenge))

    fun recoveryDeviceMessage(challenge: RecoveryRegistrationChallenge): ByteArray =
        domainMessage(RECOVERY_DEVICE_DOMAIN, recoveryRegistrationContext(challenge))

    fun sessionBindingContext(challenge: SessionBindingChallenge): ByteArray {
        IdentityRef.validate(challenge.identityRef)
        decodeCanonicalBase64Url(challenge.nonce, expectedBytes = 32)
        require(challenge.expiresAt > 0) { "La expiración del desafío no es válida." }
        return (
            "JCHAT_IDENTITY_CHALLENGE_V1\n" +
                "operation=BIND_REST_SESSION\n" +
                "challenge_id=${canonical(challenge.challengeId)}\n" +
                "user_id=${canonical(challenge.userId)}\n" +
                "session_id=${canonical(challenge.sessionId)}\n" +
                "identity_ref=${canonical(challenge.identityRef)}\n" +
                "identity_id=${canonical(challenge.identityId)}\n" +
                "device_id=${canonical(challenge.deviceId)}\n" +
                "server_id=${canonical(challenge.serverId)}\n" +
                "expires_at=${challenge.expiresAt}\n" +
                "nonce=${canonical(challenge.nonce)}\n"
            ).toByteArray(StandardCharsets.UTF_8)
    }

    fun identitySessionBindingMessage(challenge: SessionBindingChallenge): ByteArray =
        domainMessage(SESSION_IDENTITY_DOMAIN, sessionBindingContext(challenge))

    fun deviceSessionBindingMessage(challenge: SessionBindingChallenge): ByteArray =
        domainMessage(SESSION_DEVICE_DOMAIN, sessionBindingContext(challenge))

    fun deviceAuthorizationRequestMessage(
        identityId: String,
        requestId: String,
        nonce: String,
        devicePublicKey: ByteArray,
        deviceName: String,
        deviceType: String
    ): ByteArray = (
        "JCHAT_DEVICE_REQUEST_V1\n" +
            "$identityId\n$requestId\n$nonce\n${encode(devicePublicKey)}\n\n" +
            "$deviceName\n$deviceType"
        ).toByteArray(StandardCharsets.UTF_8)

    fun deviceAuthorizationApprovalMessage(
        identityId: String,
        requestId: String,
        nonce: String,
        devicePublicKey: ByteArray,
        deviceName: String,
        deviceType: String
    ): ByteArray = (
        "JCHAT_DEVICE_APPROVAL_V1\n" +
            "$identityId\n$requestId\n$nonce\n${encode(devicePublicKey)}\n\n" +
            "$deviceName\n$deviceType"
        ).toByteArray(StandardCharsets.UTF_8)

    fun encode(bytes: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    fun decodeCanonicalBase64Url(value: String, expectedBytes: Int): ByteArray {
        val decoded = try {
            Base64.getUrlDecoder().decode(value)
        } catch (exception: IllegalArgumentException) {
            throw IllegalArgumentException("El valor no es Base64URL válido.", exception)
        }
        require(decoded.size == expectedBytes && encode(decoded) == value) {
            "El valor Base64URL tiene longitud o codificación inválida."
        }
        return decoded
    }

    private fun domainMessage(domain: String, context: ByteArray): ByteArray =
        domain.toByteArray(StandardCharsets.US_ASCII) + context

    private fun canonical(value: String): String {
        require(value.matches(Regex("[A-Za-z0-9._:/-]+"))) {
            "El campo del desafío no tiene una forma canónica."
        }
        return value
    }
}
