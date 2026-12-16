package com.example.jchat.data.realtime

import com.example.jchat.data.auth.IdentityKeyService
import org.json.JSONObject
import org.json.JSONArray
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.UUID

data class ProfileAvatarManifest(
    val identityRef: String,
    val avatarVersion: Long,
    val updateId: String,
    val previousManifestHash: String,
    val status: String,
    val imageSha256: String,
    val imageSizeBytes: Long,
    val mimeType: String,
    val updatedAt: Long,
    val signingDeviceId: String,
    val signingKeyId: String
) {
    fun canonicalBytes(): ByteArray = listOf(
        "JCHAT_PROFILE_AVATAR_V1",
        identityRef,
        avatarVersion.toString(),
        updateId,
        previousManifestHash,
        status,
        imageSha256,
        imageSizeBytes.toString(),
        mimeType,
        updatedAt.toString(),
        signingDeviceId,
        signingKeyId
    ).joinToString("\n").toByteArray(StandardCharsets.UTF_8)

    fun hash(): String = ProfileAvatarProtocol.sha256Hex(
        listOf(
            "JCHAT_PROFILE_AVATAR_V1",
            identityRef,
            avatarVersion.toString(),
            updateId,
            previousManifestHash,
            status,
            imageSha256,
            imageSizeBytes.toString(),
            mimeType,
            updatedAt.toString()
        ).joinToString("\n").toByteArray(StandardCharsets.UTF_8)
    )
}

data class ProfileAvatarPolicy(
    val ownerIdentityRef: String,
    val policyVersion: Long,
    val previousPolicyHash: String,
    val privacyMode: String,
    val recipientIdentityRefs: List<String>,
    val signingDeviceId: String,
    val signingKeyId: String
) {
    fun canonicalBytes(): ByteArray = (
        listOf(
            "JCHAT_PROFILE_AVATAR_POLICY_V1",
            ownerIdentityRef,
            policyVersion.toString(),
            previousPolicyHash,
            privacyMode,
            signingDeviceId,
            signingKeyId
        ) + recipientIdentityRefs
        ).joinToString("\n").toByteArray(StandardCharsets.UTF_8)

    fun hash(): String = ProfileAvatarProtocol.sha256Hex(
        listOf(
            "JCHAT_PROFILE_AVATAR_POLICY_V1",
            ownerIdentityRef,
            policyVersion.toString(),
            previousPolicyHash,
            privacyMode
        ).plus(recipientIdentityRefs)
            .joinToString("\n")
            .toByteArray(StandardCharsets.UTF_8)
    )
}

object ProfileAvatarProtocol {
    fun manifestJson(manifest: ProfileAvatarManifest): JSONObject = JSONObject()
        .put("identity_ref", manifest.identityRef)
        .put("avatar_version", manifest.avatarVersion)
        .put("update_id", manifest.updateId)
        .put("previous_manifest_hash", manifest.previousManifestHash)
        .put("status", manifest.status)
        .put("image_sha256", manifest.imageSha256)
        .put("image_size_bytes", manifest.imageSizeBytes)
        .put("mime_type", manifest.mimeType)
        .put("updated_at", manifest.updatedAt)
        .put("signing_device_id", manifest.signingDeviceId)
        .put("signing_key_id", manifest.signingKeyId)

    fun policyJson(policy: ProfileAvatarPolicy): JSONObject = JSONObject()
        .put("owner_identity_ref", policy.ownerIdentityRef)
        .put("policy_version", policy.policyVersion)
        .put("previous_policy_hash", policy.previousPolicyHash)
        .put("privacy_mode", policy.privacyMode)
        .put("recipient_identity_refs", JSONArray(policy.recipientIdentityRefs))
        .put("signing_device_id", policy.signingDeviceId)
        .put("signing_key_id", policy.signingKeyId)

    fun parseManifest(json: JSONObject): ProfileAvatarManifest = ProfileAvatarManifest(
        identityRef = json.getString("identity_ref"),
        avatarVersion = json.getLong("avatar_version"),
        updateId = json.getString("update_id"),
        previousManifestHash = json.getString("previous_manifest_hash"),
        status = json.getString("status"),
        imageSha256 = json.getString("image_sha256"),
        imageSizeBytes = json.getLong("image_size_bytes"),
        mimeType = json.getString("mime_type"),
        updatedAt = json.getLong("updated_at"),
        signingDeviceId = json.getString("signing_device_id"),
        signingKeyId = json.getString("signing_key_id")
    )

    fun parsePolicy(json: JSONObject): ProfileAvatarPolicy {
        val recipientRefs = json.getJSONArray("recipient_identity_refs")
        return ProfileAvatarPolicy(
            ownerIdentityRef = json.getString("owner_identity_ref"),
            policyVersion = json.getLong("policy_version"),
            previousPolicyHash = json.getString("previous_policy_hash"),
            privacyMode = json.getString("privacy_mode"),
            recipientIdentityRefs = (0 until recipientRefs.length()).map(recipientRefs::getString),
            signingDeviceId = json.getString("signing_device_id"),
            signingKeyId = json.getString("signing_key_id")
        )
    }

    fun sign(manifest: ProfileAvatarManifest, devicePrivateSeed: ByteArray): ByteArray =
        IdentityKeyService.sign(devicePrivateSeed, manifest.canonicalBytes())

    fun sign(policy: ProfileAvatarPolicy, devicePrivateSeed: ByteArray): ByteArray =
        IdentityKeyService.sign(devicePrivateSeed, policy.canonicalBytes())

    fun verify(
        manifest: ProfileAvatarManifest,
        devicePublicKey: ByteArray,
        signature: ByteArray
    ): Boolean = IdentityKeyService.verify(
        devicePublicKey,
        manifest.canonicalBytes(),
        signature
    )

    fun verify(
        policy: ProfileAvatarPolicy,
        devicePublicKey: ByteArray,
        signature: ByteArray
    ): Boolean = IdentityKeyService.verify(
        devicePublicKey,
        policy.canonicalBytes(),
        signature
    )

    fun validate(manifest: ProfileAvatarManifest): Boolean {
        if (!validIdentityRef(manifest.identityRef) ||
            manifest.avatarVersion <= 0 ||
            !validUuid(manifest.updateId) ||
            !validUuid(manifest.signingDeviceId) ||
            !manifest.signingKeyId.startsWith("dk1:") ||
            !validHash(manifest.previousManifestHash, allowEmpty = true)
        ) return false

        return when (manifest.status) {
            "AVAILABLE" ->
                manifest.imageSizeBytes in 1..MAX_AVATAR_BYTES &&
                    validHash(manifest.imageSha256, allowEmpty = false) &&
                    manifest.mimeType == "image/jpeg"
            "REMOVED" ->
                manifest.imageSizeBytes == 0L &&
                    manifest.imageSha256.isEmpty() &&
                    manifest.mimeType.isEmpty()
            else -> false
        }
    }

    fun validate(policy: ProfileAvatarPolicy): Boolean =
        validIdentityRef(policy.ownerIdentityRef) &&
            policy.policyVersion > 0 &&
            validHash(policy.previousPolicyHash, allowEmpty = true) &&
            policy.privacyMode == TLS_ONLY &&
            policy.signingKeyId.startsWith("dk1:") &&
            validUuid(policy.signingDeviceId) &&
            policy.recipientIdentityRefs.size <= MAX_POLICY_RECIPIENTS &&
            policy.recipientIdentityRefs.all(::validIdentityRef) &&
            policy.recipientIdentityRefs == policy.recipientIdentityRefs.distinct().sorted()

    fun acceptsVersion(
        currentVersion: Long?,
        currentHash: String?,
        version: Long,
        stateHash: String,
        previousHash: String
    ): Boolean {
        if (currentVersion == null || currentHash == null) return true
        return when {
            version < currentVersion -> false
            version == currentVersion -> stateHash == currentHash
            version == currentVersion + 1 -> previousHash == currentHash
            else -> true
        }
    }

    private fun validIdentityRef(value: String): Boolean {
        val fingerprint = value.removePrefix(IDENTITY_REF_PREFIX)
        return value.startsWith(IDENTITY_REF_PREFIX) &&
            fingerprint.length == 43 &&
            fingerprint.all { it.isLetterOrDigit() || it == '_' || it == '-' }
    }

    private fun validHash(value: String, allowEmpty: Boolean): Boolean =
        (allowEmpty && value.isEmpty()) ||
            (value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' })

    private fun validUuid(value: String): Boolean =
        runCatching { UUID.fromString(value).toString() == value.lowercase() }.getOrDefault(false)

    fun sha256Hex(value: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(value)
            .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }

    const val TLS_ONLY = "TLS_ONLY"
    const val E2EE_DISABLED = "E2EE"
    const val IDENTITY_REF_PREFIX = "jchat:identity:v1:ed25519-sha256:"
    private const val MAX_AVATAR_BYTES = 512 * 1024L
    private const val MAX_POLICY_RECIPIENTS = 1_000
}
