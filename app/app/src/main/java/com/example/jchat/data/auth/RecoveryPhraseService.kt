package com.example.jchat.data.auth

import cash.z.ecc.android.bip39.Mnemonics.MnemonicCode
import cash.z.ecc.android.bip39.Mnemonics.WordCount
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

class RecoveryPhraseMaterial internal constructor(
    val words: CharArray,
    val publicKey: ByteArray,
    val keyId: String
) : AutoCloseable {
    override fun close() {
        words.fill('\u0000')
    }
}

object RecoveryPhraseService {
    const val PROTOCOL_VERSION = 1
    private const val RECOVERY_SALT_DOMAIN = "JCHAT-RECOVERY-SALT-V1\u0000"
    private const val RECOVERY_KEY_ID_DOMAIN = "JCHAT:RECOVERY-KEY-ID:V1\u0000"
    private const val RECOVERY_PROOF_DOMAIN = "JCHAT:RECOVERY:PROOF:V1\u0000"
    private const val ARGON2_MEMORY_KIB = 65_536
    private const val ARGON2_ITERATIONS = 3
    private const val ARGON2_PARALLELISM = 4
    private const val ED25519_SEED_BYTES = 32

    fun generate(identityRef: String): RecoveryPhraseMaterial {
        IdentityRef.validate(identityRef)
        val entropy = ByteArray(ED25519_SEED_BYTES).also(SecureRandom()::nextBytes)
        try {
            return MnemonicCode(entropy).use { mnemonic ->
                val phrase = phraseChars(mnemonic)
                try {
                    val publicKey = derivePublicKey(entropy, identityRef)
                    RecoveryPhraseMaterial(phrase, publicKey, recoveryKeyId(publicKey))
                } catch (exception: Exception) {
                    phrase.fill('\u0000')
                    throw exception
                }
            }
        } finally {
            entropy.fill(0)
        }
    }

    fun derivePublicKey(words: CharArray, identityRef: String): ByteArray {
        IdentityRef.validate(identityRef)
        val phraseCopy = words.copyOf()
        try {
            return MnemonicCode(phraseCopy).use { mnemonic ->
                mnemonic.validate()
                val entropy = mnemonic.toEntropy()
                try {
                    derivePublicKey(entropy, identityRef)
                } finally {
                    entropy.fill(0)
                }
            }
        } finally {
            phraseCopy.fill('\u0000')
        }
    }

    fun signRecoveryProof(words: CharArray, identityRef: String, message: ByteArray): ByteArray {
        IdentityRef.validate(identityRef)
        val domain = RECOVERY_PROOF_DOMAIN.toByteArray(StandardCharsets.US_ASCII)
        require(message.size > domain.size && message.startsWith(domain)) {
            "El mensaje no pertenece al propósito de prueba de recuperación."
        }
        val phraseCopy = words.copyOf()
        try {
            return MnemonicCode(phraseCopy).use { mnemonic ->
                mnemonic.validate()
                val entropy = mnemonic.toEntropy()
                try {
                    signRecoveryProofFromEntropy(entropy, identityRef, message)
                } finally {
                    entropy.fill(0)
                }
            }
        } finally {
            phraseCopy.fill('\u0000')
        }
    }

    internal fun derivePublicKeyFromEntropy(entropy: ByteArray, identityRef: String): ByteArray {
        IdentityRef.validate(identityRef)
        require(entropy.size == ED25519_SEED_BYTES) {
            "La clave de recuperación debe contener exactamente 256 bits."
        }
        return derivePublicKey(entropy, identityRef)
    }

    internal fun signRecoveryProofFromEntropy(
        entropy: ByteArray,
        identityRef: String,
        message: ByteArray
    ): ByteArray {
        IdentityRef.validate(identityRef)
        val domain = RECOVERY_PROOF_DOMAIN.toByteArray(StandardCharsets.US_ASCII)
        require(message.size > domain.size && message.startsWith(domain)) {
            "El mensaje no pertenece al propósito de prueba de recuperación."
        }
        require(entropy.size == ED25519_SEED_BYTES) {
            "La clave de recuperación debe contener exactamente 256 bits."
        }
        val seed = deriveSeed(entropy, identityRef)
        try {
            val signer = Ed25519Signer()
            signer.init(true, Ed25519PrivateKeyParameters(seed, 0))
            signer.update(message, 0, message.size)
            return signer.generateSignature()
        } finally {
            seed.fill(0)
        }
    }

    private fun ByteArray.startsWith(prefix: ByteArray): Boolean =
        prefix.indices.all { this[it] == prefix[it] }

    private fun derivePublicKey(entropy: ByteArray, identityRef: String): ByteArray {
        val seed = deriveSeed(entropy, identityRef)
        try {
            return Ed25519PrivateKeyParameters(seed, 0).generatePublicKey().encoded
        } finally {
            seed.fill(0)
        }
    }

    private fun deriveSeed(entropy: ByteArray, identityRef: String): ByteArray {
        require(entropy.size == ED25519_SEED_BYTES) {
            "La frase debe codificar exactamente 256 bits de entropía."
        }
        val identityBytes = identityRef.toByteArray(StandardCharsets.US_ASCII)
        val saltInput = RECOVERY_SALT_DOMAIN.toByteArray(StandardCharsets.US_ASCII) + identityBytes
        val salt = MessageDigest.getInstance("SHA-256").digest(saltInput)
        val seed = ByteArray(ED25519_SEED_BYTES)
        try {
            val parameters = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                .withVersion(Argon2Parameters.ARGON2_VERSION_13)
                .withMemoryAsKB(ARGON2_MEMORY_KIB)
                .withIterations(ARGON2_ITERATIONS)
                .withParallelism(ARGON2_PARALLELISM)
                .withSalt(salt)
                .build()
            Argon2BytesGenerator().apply { init(parameters) }.generateBytes(entropy, seed)
            return seed
        } catch (exception: Exception) {
            seed.fill(0)
            throw exception
        } finally {
            salt.fill(0)
            saltInput.fill(0)
            identityBytes.fill(0)
        }
    }

    private fun phraseChars(mnemonic: MnemonicCode): CharArray {
        val words = mnemonic.toList()
        val phraseLength = words.sumOf(String::length) + words.size - 1
        val phrase = CharArray(phraseLength)
        var offset = 0
        words.forEachIndexed { index, word ->
            if (index > 0) phrase[offset++] = ' '
            word.forEach { phrase[offset++] = it }
        }
        return phrase
    }

    fun recoveryKeyId(publicKey: ByteArray): String {
        require(publicKey.size == ED25519_SEED_BYTES) {
            "La clave pública Ed25519 debe tener 32 bytes."
        }
        val domain = RECOVERY_KEY_ID_DOMAIN.toByteArray(StandardCharsets.US_ASCII)
        val digest = MessageDigest.getInstance("SHA-256").digest(domain + publicKey)
        return "rk1:" + Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
    }

}
