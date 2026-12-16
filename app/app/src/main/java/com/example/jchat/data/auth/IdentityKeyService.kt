package com.example.jchat.data.auth

import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

class IdentityKeyMaterial internal constructor(
    val identityPublicKey: ByteArray,
    internal val identityPrivateSeed: ByteArray,
    val devicePublicKey: ByteArray,
    internal val devicePrivateSeed: ByteArray,
    val identityRef: String,
    val identityKeyId: String,
    val deviceKeyId: String
) : AutoCloseable {
    fun signIdentity(message: ByteArray): ByteArray =
        IdentityKeyService.sign(identityPrivateSeed, message)

    fun signDevice(message: ByteArray): ByteArray =
        IdentityKeyService.sign(devicePrivateSeed, message)

    override fun close() {
        identityPrivateSeed.fill(0)
        devicePrivateSeed.fill(0)
    }

}

class DeviceKeyMaterial internal constructor(
    val publicKey: ByteArray,
    internal val privateSeed: ByteArray,
    val keyId: String
) : AutoCloseable {
    override fun close() {
        privateSeed.fill(0)
    }
}

object IdentityKeyService {
    private const val KEY_ID_DOMAIN = "JCHAT:IDENTITY-KEY-ID:V1\u0000"
    private const val DEVICE_KEY_ID_DOMAIN = "JCHAT:DEVICE-KEY-ID:V1\u0000"
    private const val SEED_BYTES = 32

    fun generate(): IdentityKeyMaterial {
        val identitySeed = ByteArray(SEED_BYTES).also(SecureRandom()::nextBytes)
        val deviceSeed = ByteArray(SEED_BYTES).also(SecureRandom()::nextBytes)
        try {
            val identityPublicKey = publicKey(identitySeed)
            val devicePublicKey = publicKey(deviceSeed)
            return IdentityKeyMaterial(
                identityPublicKey = identityPublicKey,
                identityPrivateSeed = identitySeed,
                devicePublicKey = devicePublicKey,
                devicePrivateSeed = deviceSeed,
                identityRef = IdentityRef.fromPublicKey(identityPublicKey),
                identityKeyId = keyId(KEY_ID_DOMAIN, identityPublicKey, "ik1:"),
                deviceKeyId = keyId(DEVICE_KEY_ID_DOMAIN, devicePublicKey, "dk1:")
            )
        } catch (exception: Exception) {
            identitySeed.fill(0)
            deviceSeed.fill(0)
            throw exception
        }

    }

    fun generateDevice(): DeviceKeyMaterial {
        val seed = ByteArray(SEED_BYTES).also(SecureRandom()::nextBytes)
        return try {
            val devicePublicKey = publicKey(seed)
            DeviceKeyMaterial(
                publicKey = devicePublicKey,
                privateSeed = seed,
                keyId = keyId(DEVICE_KEY_ID_DOMAIN, devicePublicKey, "dk1:")
            )
        } catch (exception: Exception) {
            seed.fill(0)
            throw exception
        }
    }

    fun sign(seed: ByteArray, message: ByteArray): ByteArray {
        require(seed.size == SEED_BYTES) { "La semilla Ed25519 debe tener 32 bytes." }
        require(message.isNotEmpty()) { "El mensaje que se firma no puede estar vacío." }
        val signer = Ed25519Signer()
        signer.init(true, Ed25519PrivateKeyParameters(seed, 0))
        signer.update(message, 0, message.size)
        return signer.generateSignature()
    }

    fun verify(publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean {
        if (publicKey.size != SEED_BYTES || signature.size != 64 || message.isEmpty()) return false
        return try {
            val verifier = Ed25519Signer()
            verifier.init(false, Ed25519PublicKeyParameters(publicKey, 0))
            verifier.update(message, 0, message.size)
            verifier.verifySignature(signature)
        } catch (_: IllegalArgumentException) {
            false
        }
    }

    fun deviceKeyId(publicKey: ByteArray): String {
        require(publicKey.size == SEED_BYTES) { "La clave pública de dispositivo debe tener 32 bytes." }
        return keyId(DEVICE_KEY_ID_DOMAIN, publicKey, "dk1:")
    }

    private fun publicKey(seed: ByteArray): ByteArray =
        Ed25519PrivateKeyParameters(seed, 0).generatePublicKey().encoded

    private fun keyId(domain: String, publicKey: ByteArray, prefix: String): String {
        val domainBytes = domain.toByteArray(StandardCharsets.US_ASCII)
        val digestInput = domainBytes + publicKey
        val digest = MessageDigest.getInstance("SHA-256").digest(digestInput)
        return try {
            prefix + Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
        } finally {
            digest.fill(0)
            digestInput.fill(0)
            domainBytes.fill(0)
        }
    }
}
