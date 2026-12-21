package com.example.jchat.data.auth

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

class RecoveryCodeMaterial internal constructor(
    val code: CharArray,
    val publicKey: ByteArray,
    val keyId: String
) : AutoCloseable {
    override fun close() {
        code.fill('\u0000')
    }
}

object RecoveryCodeService {
    const val FORMAT_VERSION = 1
    const val PROTOCOL_VERSION = RecoveryPhraseService.PROTOCOL_VERSION
    private const val PREFIX = "JCR1-"
    private const val ENTROPY_BYTES = 32
    private const val CHECKSUM_BYTES = 3
    private const val CHECKSUM_DOMAIN = "JCHAT-RECOVERY-CODE-CHECKSUM-V1\u0000"
    private val BASE64_URL_PATTERN = Regex("[A-Za-z0-9_-]+")

    fun generate(identityRef: String): RecoveryCodeMaterial {
        IdentityRef.validate(identityRef)
        val entropy = ByteArray(ENTROPY_BYTES).also(SecureRandom()::nextBytes)
        try {
            val code = encodeEntropy(entropy)
            try {
                val publicKey = RecoveryPhraseService.derivePublicKeyFromEntropy(
                    entropy,
                    identityRef
                )
                return RecoveryCodeMaterial(
                    code = code,
                    publicKey = publicKey,
                    keyId = RecoveryPhraseService.recoveryKeyId(publicKey)
                )
            } catch (exception: Exception) {
                code.fill('\u0000')
                throw exception
            }
        } finally {
            entropy.fill(0)
        }
    }

    fun derivePublicKey(code: CharArray, identityRef: String): ByteArray {
        val entropy = decodeEntropy(code)
        try {
            return RecoveryPhraseService.derivePublicKeyFromEntropy(entropy, identityRef)
        } finally {
            entropy.fill(0)
        }
    }

    fun matchesPublicKey(
        code: CharArray,
        identityRef: String,
        expectedPublicKey: ByteArray
    ): Boolean {
        val publicKey = derivePublicKey(code, identityRef)
        return try {
            MessageDigest.isEqual(publicKey, expectedPublicKey)
        } finally {
            publicKey.fill(0)
        }
    }

    fun signRecoveryProof(
        code: CharArray,
        identityRef: String,
        message: ByteArray
    ): ByteArray {
        val entropy = decodeEntropy(code)
        try {
            return RecoveryPhraseService.signRecoveryProofFromEntropy(
                entropy,
                identityRef,
                message
            )
        } finally {
            entropy.fill(0)
        }
    }

    internal fun encodeEntropy(entropy: ByteArray): CharArray {
        require(entropy.size == ENTROPY_BYTES) {
            "La clave de recuperación debe contener exactamente 256 bits."
        }
        val payload = Base64.getUrlEncoder().withoutPadding().encodeToString(entropy)
        val groups = payload.chunked(4).joinToString(".")
        return "$PREFIX$groups.${checksum(entropy)}".toCharArray()
    }

    internal fun decodeEntropy(code: CharArray): ByteArray = parseCode(code).entropy

    private fun parseCode(code: CharArray): ParsedCode {
        val value = String(code).trim()
        require(value.startsWith(PREFIX)) {
            "La clave no tiene un formato JCR1 compatible."
        }
        val body = value.removePrefix(PREFIX)
        val checksumSeparator = body.lastIndexOf('.')
        require(checksumSeparator > 0) {
            "La clave de recuperación está incompleta."
        }
        val groupedPayload = body.substring(0, checksumSeparator)
        val suppliedChecksum = body.substring(checksumSeparator + 1)
        val groups = groupedPayload.split('.')
        require(
            groups.size > 1 &&
                groups.dropLast(1).all { it.length == 4 } &&
                groups.last().length in 1..4
        ) {
            "El formato de los grupos de la clave no es válido."
        }
        val payload = groups.joinToString("")
        require(payload.length == 43 && payload.matches(BASE64_URL_PATTERN)) {
            "La clave debe contener los 256 bits completos."
        }
        require(groups == payload.chunked(4) && suppliedChecksum.length == 4 &&
            suppliedChecksum.matches(BASE64_URL_PATTERN)) {
            "El formato de la clave de recuperación no es válido."
        }

        val entropy = try {
            Base64.getUrlDecoder().decode(payload)
        } catch (exception: IllegalArgumentException) {
            throw IllegalArgumentException("La clave de recuperación no es válida.", exception)
        }
        if (entropy.size != ENTROPY_BYTES) {
            entropy.fill(0)
            throw IllegalArgumentException("La clave debe contener los 256 bits completos.")
        }
        val canonicalPayload = Base64.getUrlEncoder().withoutPadding().encodeToString(entropy)
        if (canonicalPayload != payload) {
            entropy.fill(0)
            throw IllegalArgumentException("La codificación de la clave no es canónica.")
        }

        val expectedChecksum = checksum(entropy)
        val matches = MessageDigest.isEqual(
            expectedChecksum.toByteArray(StandardCharsets.US_ASCII),
            suppliedChecksum.toByteArray(StandardCharsets.US_ASCII)
        )
        if (!matches) {
            entropy.fill(0)
            throw IllegalArgumentException(
                "La clave de recuperación está dañada o fue escrita incorrectamente."
            )
        }
        return ParsedCode(payload, entropy)
    }

    private fun checksum(entropy: ByteArray): String {
        val domain = CHECKSUM_DOMAIN.toByteArray(StandardCharsets.US_ASCII)
        val input = domain + entropy
        val digest = MessageDigest.getInstance("SHA-256").digest(input)
        val checksumBytes = digest.copyOf(CHECKSUM_BYTES)
        return try {
            Base64.getUrlEncoder().withoutPadding().encodeToString(checksumBytes)
        } finally {
            input.fill(0)
            digest.fill(0)
            checksumBytes.fill(0)
        }
    }

    private data class ParsedCode(val payload: String, val entropy: ByteArray)

}
