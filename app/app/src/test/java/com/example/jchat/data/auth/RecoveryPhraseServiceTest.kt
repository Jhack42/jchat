package com.example.jchat.data.auth

import cash.z.ecc.android.bip39.Mnemonics.ChecksumException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class RecoveryPhraseServiceTest {
    @Test
    fun derivesTheExpectedEd25519PublicKeyFromTheStandardTwentyFourWordVector() {
        val phrase = ("abandon ".repeat(23) + "art").toCharArray()
        val expected = hex("2ce0635315a7907573d65329369491129e4e20cea234f08c4ce300c82cf6cf95")

        assertArrayEquals(expected, RecoveryPhraseService.derivePublicKey(phrase, IDENTITY_REF))
    }

    @Test
    fun derivesRecoveryKeyFromAnIdentityReferenceAnchoredToAnotherPublicKey() {
        val phrase = ("abandon ".repeat(23) + "art").toCharArray()
        val genesisPublicKey = hex("03a107bff3ce10be1d70dd18e74bc09967e4d6309ba50d5f1ddc8664125531b8")
        val identityRef = IdentityRef.fromPublicKey(genesisPublicKey)

        assertEquals(
            "jchat:identity:v1:ed25519-sha256:Vkdap1RjR0wChd9dvyvKtz2mUTWIOem3dIGy6rEHcIw",
            identityRef
        )
        assertArrayEquals(
            hex("9563332d7ceaf9d6ecb3d49656bb59616c61dd1a480304f544f68eb8be2a6f01"),
            RecoveryPhraseService.derivePublicKey(phrase, identityRef)
        )
    }

    @Test
    fun bindsTheRecoveryKeyToTheExactIdentityReference() {
        val phrase = ("abandon ".repeat(23) + "art").toCharArray()
        val firstPublicKey = RecoveryPhraseService.derivePublicKey(phrase, IDENTITY_REF)
        val otherIdentityRef =
            "jchat:identity:v1:ed25519-sha256:Vkdap1RjR0wChd9dvyvKtz2mUTWIOem3dIGy6rEHcIw"

        assertNotEquals(
            firstPublicKey.toList(),
            RecoveryPhraseService.derivePublicKey(phrase, otherIdentityRef).toList()
        )
    }

    @Test
    fun signsTheSameRecoveryProofVectorExpectedByTheBackend() {
        val phrase = ("abandon ".repeat(23) + "art").toCharArray()
        val challenge = RecoveryRegistrationChallenge(
            challengeId = "00000000-0000-4000-8000-000000000001",
            operation = "REGISTER_RECOVERY_KEY",
            userId = "42",
            sessionId = "00000000-0000-4000-8000-000000000005",
            identityId = "00000000-0000-4000-8000-000000000002",
            identityRef = "jchat:identity:v1:ed25519-sha256:Vkdap1RjR0wChd9dvyvKtz2mUTWIOem3dIGy6rEHcIw",
            deviceId = "00000000-0000-4000-8000-000000000003",
            serverId = "00000000-0000-4000-8000-000000000004",
            expiresAt = 1_893_456_000,
            nonce = "AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE",
            recoveryKeyId = "rk1:H_0l_KftxGmBw2YCorGcGhOnWThDOPACQmBaAh4_WB8",
            recoveryPublicKey = "lWMzLXzq-dbss9SWVrtZYWxh3RpIAwT1RPaOuL4qbwE"
        )
        val message = IdentityProtocol.recoveryProofMessage(challenge)
        val expected = hex(
            "c71b74cb6f5d6b540fcfb596e90da13b73cfc6f8f0e5eae5211547060fc579fd" +
                "14089334ac69953d3449225aadf6bc16408e98d52f927d16626181dc2d8bb009"
        )
        val publicKey = IdentityProtocol.decodeCanonicalBase64Url(
            challenge.recoveryPublicKey,
            expectedBytes = 32
        )

        assertArrayEquals(
            expected,
            RecoveryPhraseService.signRecoveryProof(phrase, challenge.identityRef, message)
        )
        assertEquals(challenge.recoveryKeyId, RecoveryPhraseService.recoveryKeyId(publicKey))
    }

    @Test
    fun refusesToSignMessagesOutsideTheRecoveryProofDomain() {
        val phrase = ("abandon ".repeat(23) + "art").toCharArray()

        assertThrows(IllegalArgumentException::class.java) {
            RecoveryPhraseService.signRecoveryProof(
                phrase,
                IDENTITY_REF,
                "JCHAT:IDENTITY:ROTATION:V1\u0000payload".toByteArray(Charsets.UTF_8)
            )
        }
    }

    @Test
    fun rejectsInvalidMnemonicChecksum() {
        val phrase = ("abandon ".repeat(24)).trim().toCharArray()

        assertThrows(ChecksumException::class.java) {
            RecoveryPhraseService.derivePublicKey(phrase, IDENTITY_REF)
        }
    }

    @Test
    fun rejectsMalformedIdentityReferencesBeforeDerivation() {
        assertThrows(IllegalArgumentException::class.java) {
            RecoveryPhraseService.derivePublicKey(
                ("abandon ".repeat(23) + "art").toCharArray(),
                "jchat:identity:v1:ed25519-sha256:invalid"
            )
        }
    }

    private fun hex(value: String): ByteArray =
        value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private companion object {
        const val IDENTITY_REF =
            "jchat:identity:v1:ed25519-sha256:If4x36FUomFia_hUBG_SJxt77UtqvkWqWId-9H-XIbk"
    }
}
