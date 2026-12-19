package com.example.jchat.data.auth

import java.security.MessageDigest
import java.util.Base64

object IdentityRef {
    private const val PREFIX = "jchat:identity:v1:ed25519-sha256:"

    fun directConversationId(
        serverOrigin: String,
        identityRefA: String,
        identityRefB: String
    ): String {
        validate(identityRefA)
        validate(identityRefB)
        val normalizedOrigin = serverOrigin.trim().trimEnd('/')
        require(normalizedOrigin.isNotBlank()) { "El servidor de la conversación es requerido." }
        val principalA = "server=${normalizedOrigin.lowercase()}\nidentity_ref=$identityRefA"
        val principalB = "server=${normalizedOrigin.lowercase()}\nidentity_ref=$identityRefB"
        val principals = listOf(principalA, principalB).sorted()
        val digest = try {
            MessageDigest.getInstance("SHA-256").digest(
                "${principals[0]}\n${principals[1]}".toByteArray(Charsets.UTF_8)
            )
        } finally {
            Unit
        }
        return try {
            "direct:v1:" + Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
        } finally {
            digest.fill(0)
        }
    }

    fun fromPublicKey(publicKey: ByteArray): String {
        require(publicKey.size == 32) { "La clave pública Ed25519 debe tener 32 bytes." }
        val fingerprint = MessageDigest.getInstance("SHA-256").digest(publicKey)
        return try {
            PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(fingerprint)
        } finally {
            fingerprint.fill(0)
        }
    }

    fun validate(value: String) {
        require(value.startsWith(PREFIX)) {
            "La referencia de identidad no tiene el formato admitido."
        }
        val encodedFingerprint = value.removePrefix(PREFIX)
        require(encodedFingerprint.length == 43 && encodedFingerprint.matches(Regex("[A-Za-z0-9_-]+"))) {
            "La huella de identidad no tiene el formato Base64URL esperado."
        }
        val fingerprint = try {
            Base64.getUrlDecoder().decode(encodedFingerprint)
        } catch (exception: IllegalArgumentException) {
            throw IllegalArgumentException("La huella de identidad no es Base64URL válida.", exception)
        }
        try {
            require(fingerprint.size == 32) { "La huella de identidad debe tener 32 bytes." }
            require(Base64.getUrlEncoder().withoutPadding().encodeToString(fingerprint) == encodedFingerprint) {
                "La huella de identidad no tiene una codificación Base64URL canónica."
            }
        } finally {
            fingerprint.fill(0)
        }
    }
}
