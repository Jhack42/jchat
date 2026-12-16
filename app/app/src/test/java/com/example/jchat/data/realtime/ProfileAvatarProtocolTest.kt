package com.example.jchat.data.realtime

import com.example.jchat.data.auth.IdentityKeyService
import com.example.jchat.data.auth.IdentityRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class ProfileAvatarProtocolTest {
    @Test
    fun verifiesSignedManifestAndRejectsChangedMetadata() {
        val device = IdentityKeyService.generateDevice()
        try {
            val manifest = ProfileAvatarManifest(
                identityRef = IdentityRef.fromPublicKey(device.publicKey),
                avatarVersion = 1,
                updateId = UUID.randomUUID().toString(),
                previousManifestHash = "",
                status = "AVAILABLE",
                imageSha256 = "a".repeat(64),
                imageSizeBytes = 128,
                mimeType = "image/jpeg",
                updatedAt = 1_700_000_000_000,
                signingDeviceId = UUID.randomUUID().toString(),
                signingKeyId = device.keyId
            )
            val signature = ProfileAvatarProtocol.sign(manifest, device.privateSeed)

            assertTrue(ProfileAvatarProtocol.validate(manifest))
            assertTrue(ProfileAvatarProtocol.verify(manifest, device.publicKey, signature))
            assertFalse(
                ProfileAvatarProtocol.verify(
                    manifest.copy(imageSizeBytes = manifest.imageSizeBytes + 1),
                    device.publicKey,
                    signature
                )
            )
        } finally {
            device.close()
        }
    }

    @Test
    fun requiresSortedUniqueIdentityGrantsAndTlsOnly() {
        val device = IdentityKeyService.generateDevice()
        try {
            val owner = IdentityRef.fromPublicKey(device.publicKey)
            val policy = ProfileAvatarPolicy(
                ownerIdentityRef = owner,
                policyVersion = 1,
                previousPolicyHash = "",
                privacyMode = ProfileAvatarProtocol.TLS_ONLY,
                recipientIdentityRefs = listOf(owner),
                signingDeviceId = UUID.randomUUID().toString(),
                signingKeyId = device.keyId
            )
            val signature = ProfileAvatarProtocol.sign(policy, device.privateSeed)

            assertTrue(ProfileAvatarProtocol.validate(policy))
            assertTrue(ProfileAvatarProtocol.verify(policy, device.publicKey, signature))
            assertFalse(ProfileAvatarProtocol.validate(policy.copy(privacyMode = "E2EE")))
            assertFalse(
                ProfileAvatarProtocol.validate(
                    policy.copy(recipientIdentityRefs = listOf(owner, owner))
                )
            )
        } finally {
            device.close()
        }
    }

    @Test
    fun authorizedDevicesCanResignTheSameVersionWithoutForkingItsSemanticHash() {
        val identity = IdentityKeyService.generate()
        val firstDevice = IdentityKeyService.generateDevice()
        val secondDevice = IdentityKeyService.generateDevice()
        try {
            val updateId = UUID.randomUUID().toString()
            val manifestFromFirst = ProfileAvatarManifest(
                identityRef = identity.identityRef,
                avatarVersion = 2,
                updateId = updateId,
                previousManifestHash = "b".repeat(64),
                status = "AVAILABLE",
                imageSha256 = "a".repeat(64),
                imageSizeBytes = 128,
                mimeType = "image/jpeg",
                updatedAt = 1_700_000_000_000,
                signingDeviceId = UUID.randomUUID().toString(),
                signingKeyId = firstDevice.keyId
            )
            val manifestFromSecond = manifestFromFirst.copy(
                signingDeviceId = UUID.randomUUID().toString(),
                signingKeyId = secondDevice.keyId
            )
            val firstSignature = ProfileAvatarProtocol.sign(
                manifestFromFirst,
                firstDevice.privateSeed
            )
            val secondSignature = ProfileAvatarProtocol.sign(
                manifestFromSecond,
                secondDevice.privateSeed
            )

            assertEquals(manifestFromFirst.hash(), manifestFromSecond.hash())
            assertTrue(
                ProfileAvatarProtocol.verify(
                    manifestFromFirst,
                    firstDevice.publicKey,
                    firstSignature
                )
            )
            assertTrue(
                ProfileAvatarProtocol.verify(
                    manifestFromSecond,
                    secondDevice.publicKey,
                    secondSignature
                )
            )
        } finally {
            identity.close()
            firstDevice.close()
            secondDevice.close()
        }
    }

    @Test
    fun detectsRegressionsAndContiguousForksButAcceptsSignedCheckpointsAfterMissedVersions() {
        assertTrue(
            ProfileAvatarProtocol.acceptsVersion(
                currentVersion = null,
                currentHash = null,
                version = 1,
                stateHash = "a".repeat(64),
                previousHash = ""
            )
        )
        assertTrue(
            ProfileAvatarProtocol.acceptsVersion(
                currentVersion = 2,
                currentHash = "b".repeat(64),
                version = 2,
                stateHash = "b".repeat(64),
                previousHash = "a".repeat(64)
            )
        )
        assertFalse(
            ProfileAvatarProtocol.acceptsVersion(
                currentVersion = 2,
                currentHash = "b".repeat(64),
                version = 2,
                stateHash = "c".repeat(64),
                previousHash = "a".repeat(64)
            )
        )
        assertFalse(
            ProfileAvatarProtocol.acceptsVersion(
                currentVersion = 2,
                currentHash = "b".repeat(64),
                version = 3,
                stateHash = "c".repeat(64),
                previousHash = "a".repeat(64)
            )
        )
        assertTrue(
            ProfileAvatarProtocol.acceptsVersion(
                currentVersion = 2,
                currentHash = "b".repeat(64),
                version = 3,
                stateHash = "c".repeat(64),
                previousHash = "b".repeat(64)
            )
        )
        assertTrue(
            ProfileAvatarProtocol.acceptsVersion(
                currentVersion = 2,
                currentHash = "b".repeat(64),
                version = 5,
                stateHash = "c".repeat(64),
                previousHash = "d".repeat(64)
            )
        )
        assertFalse(
            ProfileAvatarProtocol.acceptsVersion(
                currentVersion = 2,
                currentHash = "b".repeat(64),
                version = 1,
                stateHash = "c".repeat(64),
                previousHash = ""
            )
        )
    }
}
