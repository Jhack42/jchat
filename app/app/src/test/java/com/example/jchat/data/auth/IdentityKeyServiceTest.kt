package com.example.jchat.data.auth

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IdentityKeyServiceTest {
    @Test
    fun generatesIndependentIdentityAndDeviceKeysThatSignWithTheirOwnPublicKeys() {
        val material = IdentityKeyService.generate()
        val message = "JCHAT_IDENTITY_KEY_TEST_V1".toByteArray(Charsets.UTF_8)

        assertEquals(32, material.identityPublicKey.size)
        assertEquals(32, material.devicePublicKey.size)
        assertFalse(material.identityPublicKey.contentEquals(material.devicePublicKey))
        assertEquals(IdentityRef.fromPublicKey(material.identityPublicKey), material.identityRef)
        assertTrue(material.identityKeyId.startsWith("ik1:"))
        assertTrue(material.deviceKeyId.startsWith("dk1:"))

        val identitySignature = material.signIdentity(message)
        val deviceSignature = material.signDevice(message)
        assertTrue(IdentityKeyService.verify(material.identityPublicKey, message, identitySignature))
        assertTrue(IdentityKeyService.verify(material.devicePublicKey, message, deviceSignature))
        assertFalse(IdentityKeyService.verify(material.devicePublicKey, message, identitySignature))
    }

    @Test
    fun clearsPrivateSeedsWhenMaterialIsClosed() {
        val material = IdentityKeyService.generate()
        val identitySeed = material.identityPrivateSeed
        val deviceSeed = material.devicePrivateSeed
        assertTrue(identitySeed.any { it != 0.toByte() })
        assertTrue(deviceSeed.any { it != 0.toByte() })

        material.close()

        assertArrayEquals(ByteArray(32), identitySeed)
        assertArrayEquals(ByteArray(32), deviceSeed)
    }

    @Test
    fun validatesIdentityReferencesByCanonicalEncoding() {
        val material = IdentityKeyService.generate()
        IdentityRef.validate(material.identityRef)
        assertEquals(material.identityRef, IdentityRef.fromPublicKey(material.identityPublicKey))
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            IdentityRef.validate(material.identityRef + "=")
        }
    }
}
