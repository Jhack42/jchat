package org.benchmark.identity;

import cash.z.ecc.android.bip39.Mnemonics;
import org.bouncycastle.crypto.generators.Argon2BytesGenerator;
import org.bouncycastle.crypto.params.Argon2Parameters;
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IdentityCryptoTest {
    @Test
    void verifiesEd25519ProofsUsingRawPublicKeys() throws Exception {
        var keyPair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        byte[] encodedKey = keyPair.getPublic().getEncoded();
        byte[] rawKey = Arrays.copyOfRange(encodedKey, encodedKey.length - 32, encodedKey.length);
        byte[] message = "JCHAT_TEST_PROOF_V1".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Signature signer = Signature.getInstance("Ed25519");
        signer.initSign(keyPair.getPrivate());
        signer.update(message);
        byte[] signature = signer.sign();

        assertTrue(IdentityCrypto.verify(rawKey, message, signature));
        assertFalse(IdentityCrypto.verify(rawKey, "different".getBytes(), signature));
    }

    @Test
    void rejectsMalformedPublicKeys() {
        assertThrows(IllegalArgumentException.class, () -> IdentityCrypto.decodeKey("not-a-key"));
    }

    @Test
    void verifiesAndroidRecoveryPhraseInteroperabilityVector() throws Exception {
        byte[] recoveryPublicKey = hex(
                "9563332d7ceaf9d6ecb3d49656bb59616c61dd1a480304f544f68eb8be2a6f01");
        byte[] genesisPublicKey = hex(
                "03a107bff3ce10be1d70dd18e74bc09967e4d6309ba50d5f1ddc8664125531b8");
        assertEquals(
                "jchat:identity:v1:ed25519-sha256:Vkdap1RjR0wChd9dvyvKtz2mUTWIOem3dIGy6rEHcIw",
                IdentityCrypto.identityRef(genesisPublicKey));
        assertEquals(
                "rk1:H_0l_KftxGmBw2YCorGcGhOnWThDOPACQmBaAh4_WB8",
                IdentityCrypto.recoveryKeyId(recoveryPublicKey));
        byte[] context = IdentityCrypto.recoveryRegistrationContext(
                "REGISTER_RECOVERY_KEY",
                "00000000-0000-4000-8000-000000000001",
                42,
                "00000000-0000-4000-8000-000000000005",
                IdentityCrypto.identityRef(genesisPublicKey),
                "00000000-0000-4000-8000-000000000002",
                "00000000-0000-4000-8000-000000000003",
                "00000000-0000-4000-8000-000000000004",
                1_893_456_000L,
                "AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE",
                IdentityCrypto.recoveryKeyId(recoveryPublicKey),
                IdentityCrypto.encode(recoveryPublicKey));
        byte[] message = IdentityCrypto.recoveryProofMessage(context);
        byte[] signature = hex(
                "c71b74cb6f5d6b540fcfb596e90da13b73cfc6f8f0e5eae5211547060fc579fd"
                        + "14089334ac69953d3449225aadf6bc16408e98d52f927d16626181dc2d8bb009");

        assertTrue(IdentityCrypto.verify(recoveryPublicKey, message, signature));
        message[0] ^= 1;
        assertFalse(IdentityCrypto.verify(recoveryPublicKey, message, signature));
    }

    @Test
    void derivesTheAndroidRecoveryPublicKeyFromTheSameTwentyFourWordVector() throws Exception {
        char[] phrase = ("abandon ".repeat(23) + "art").toCharArray();
        byte[] entropy = null;
        byte[] saltInput = null;
        byte[] salt = null;
        byte[] seed = new byte[32];
        try (Mnemonics.MnemonicCode mnemonic = new Mnemonics.MnemonicCode(phrase, "en")) {
            mnemonic.validate();
            entropy = mnemonic.toEntropy();
            assertArrayEquals(new byte[32], entropy);
            String identityRef = IdentityCrypto.identityRef(hex(
                    "03a107bff3ce10be1d70dd18e74bc09967e4d6309ba50d5f1ddc8664125531b8"));
            saltInput = ("JCHAT-RECOVERY-SALT-V1\0" + identityRef)
                    .getBytes(StandardCharsets.US_ASCII);
            salt = MessageDigest.getInstance("SHA-256").digest(saltInput);
            Argon2Parameters parameters = new Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                    .withVersion(Argon2Parameters.ARGON2_VERSION_13)
                    .withMemoryAsKB(65_536)
                    .withIterations(3)
                    .withParallelism(4)
                    .withSalt(salt)
                    .build();
            Argon2BytesGenerator generator = new Argon2BytesGenerator();
            generator.init(parameters);
            generator.generateBytes(entropy, seed);
            assertArrayEquals(
                    hex("9563332d7ceaf9d6ecb3d49656bb59616c61dd1a480304f544f68eb8be2a6f01"),
                    new Ed25519PrivateKeyParameters(seed, 0).generatePublicKey().getEncoded());
        } finally {
            Arrays.fill(phrase, '\0');
            if (entropy != null) Arrays.fill(entropy, (byte) 0);
            if (saltInput != null) Arrays.fill(saltInput, (byte) 0);
            if (salt != null) Arrays.fill(salt, (byte) 0);
            Arrays.fill(seed, (byte) 0);
        }
    }

    @Test
    void recoveryProofCannotAuthorizeAnotherOperation() throws Exception {
        byte[] recoveryPublicKey = hex(
                "9563332d7ceaf9d6ecb3d49656bb59616c61dd1a480304f544f68eb8be2a6f01");
        byte[] identityPublicKey = hex(
                "03a107bff3ce10be1d70dd18e74bc09967e4d6309ba50d5f1ddc8664125531b8");
        String identityRef = IdentityCrypto.identityRef(identityPublicKey);
        String recoveryKeyId = IdentityCrypto.recoveryKeyId(recoveryPublicKey);
        String encodedPublicKey = IdentityCrypto.encode(recoveryPublicKey);
        byte[] signature = hex(
                "c71b74cb6f5d6b540fcfb596e90da13b73cfc6f8f0e5eae5211547060fc579fd"
                        + "14089334ac69953d3449225aadf6bc16408e98d52f927d16626181dc2d8bb009");
        byte[] registrationContext = recoveryContext(
                "REGISTER_RECOVERY_KEY", identityRef, recoveryKeyId, encodedPublicKey);
        byte[] revocationContext = recoveryContext(
                "REVOKE_RECOVERY_KEY", identityRef, recoveryKeyId, encodedPublicKey);

        assertTrue(IdentityCrypto.verify(
                recoveryPublicKey, IdentityCrypto.recoveryProofMessage(registrationContext), signature));
        assertFalse(IdentityCrypto.verify(
                recoveryPublicKey, IdentityCrypto.recoveryAuthorizationMessage(registrationContext), signature));
        assertFalse(IdentityCrypto.verify(
                recoveryPublicKey, IdentityCrypto.recoveryProofMessage(revocationContext), signature));
    }

    @Test
    void verifiesIdentityDeviceAndRecoveryAuthorizationWithSeparateKeys() throws Exception {
        var keyGenerator = KeyPairGenerator.getInstance("Ed25519");
        var identityPair = keyGenerator.generateKeyPair();
        var devicePair = keyGenerator.generateKeyPair();
        var recoveryPair = keyGenerator.generateKeyPair();
        byte[] identityPublicKey = rawPublicKey(identityPair.getPublic().getEncoded());
        byte[] devicePublicKey = rawPublicKey(devicePair.getPublic().getEncoded());
        byte[] recoveryPublicKey = rawPublicKey(recoveryPair.getPublic().getEncoded());
        String identityRef = "jchat:identity:v1:ed25519-sha256:"
                + "Vkdap1RjR0wChd9dvyvKtz2mUTWIOem3dIGy6rEHcIw";
        String recoveryKeyId = IdentityCrypto.recoveryKeyId(recoveryPublicKey);
        byte[] context = IdentityCrypto.recoveryRegistrationContext(
                "REGISTER_RECOVERY_KEY",
                "00000000-0000-4000-8000-000000000001",
                42,
                "00000000-0000-4000-8000-000000000005",
                identityRef,
                "00000000-0000-4000-8000-000000000002",
                "00000000-0000-4000-8000-000000000003",
                "00000000-0000-4000-8000-000000000004",
                1_893_456_000L,
                "AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE",
                recoveryKeyId,
                IdentityCrypto.encode(recoveryPublicKey));
        byte[] identitySignature = sign(
                identityPair.getPrivate(), IdentityCrypto.recoveryAuthorizationMessage(context));
        byte[] deviceSignature = sign(
                devicePair.getPrivate(), IdentityCrypto.recoveryDeviceMessage(context));
        byte[] recoverySignature = sign(
                recoveryPair.getPrivate(), IdentityCrypto.recoveryProofMessage(context));

        assertTrue(IdentityCrypto.verify(
                identityPublicKey, IdentityCrypto.recoveryAuthorizationMessage(context), identitySignature));
        assertTrue(IdentityCrypto.verify(
                devicePublicKey, IdentityCrypto.recoveryDeviceMessage(context), deviceSignature));
        assertTrue(IdentityCrypto.verify(
                recoveryPublicKey, IdentityCrypto.recoveryProofMessage(context), recoverySignature));
        assertFalse(IdentityCrypto.verify(
                identityPublicKey, IdentityCrypto.recoveryAuthorizationMessage(context), deviceSignature));
        assertFalse(IdentityCrypto.verify(
                devicePublicKey, IdentityCrypto.recoveryDeviceMessage(context), recoverySignature));

        byte[] alteredSignature = recoverySignature.clone();
        alteredSignature[0] ^= 1;
        assertFalse(IdentityCrypto.verify(
                recoveryPublicKey, IdentityCrypto.recoveryProofMessage(context), alteredSignature));
    }

    @Test
    void rejectsNonCanonicalBase64UrlKeysAndSignatures() {
        assertThrows(IllegalArgumentException.class, () -> IdentityCrypto.decodeKey(
                "LOBjUxWnkHVz1lMpNpSREp5OIM6iNPCMTOMAyCz2z5U="));
        assertThrows(IllegalArgumentException.class, () -> IdentityCrypto.decodeSignature(
                IdentityCrypto.encode(new byte[64]) + "="));
    }

    @Test
    void buildsTheCanonicalBootstrapMessageUsedByAndroid() {
        String expected = "JCHAT_IDENTITY_BOOTSTRAP_V2\n"
                + "user_id=42\n"
                + "identity_id=00000000-0000-4000-8000-000000000002\n"
                + "challenge_id=00000000-0000-4000-8000-000000000001\n"
                + "nonce=AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE\n"
                + "identity_public_key=LOBjUxWnkHVz1lMpNpSREp5OIM6iNPCMTOMAyCz2z5U\n"
                + "device_public_key=LOBjUxWnkHVz1lMpNpSREp5OIM6iNPCMTOMAyCz2z5U\n"
                + "device_id=00000000-0000-4000-8000-000000000003\n"
                + "device_encryption_public_key=\n"
                + "server_id=00000000-0000-4000-8000-000000000004\n"
                + "expires_at=1893456000\n";
        assertArrayEquals(expected.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                IdentityCrypto.identityBootstrapMessage(
                        42,
                        "00000000-0000-4000-8000-000000000002",
                        "00000000-0000-4000-8000-000000000001",
                        "AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE",
                        "LOBjUxWnkHVz1lMpNpSREp5OIM6iNPCMTOMAyCz2z5U",
                        "LOBjUxWnkHVz1lMpNpSREp5OIM6iNPCMTOMAyCz2z5U",
                        "00000000-0000-4000-8000-000000000003",
                        "",
                        "00000000-0000-4000-8000-000000000004",
                        1_893_456_000L));
    }

    private static byte[] hex(String value) {
        byte[] bytes = new byte[value.length() / 2];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) Integer.parseInt(value.substring(i * 2, i * 2 + 2), 16);
        }
        return bytes;
    }

    private static byte[] recoveryContext(
            String operation,
            String identityRef,
            String recoveryKeyId,
            String encodedPublicKey) throws Exception {
        return IdentityCrypto.recoveryRegistrationContext(
                operation,
                "00000000-0000-4000-8000-000000000001",
                42,
                "00000000-0000-4000-8000-000000000005",
                identityRef,
                "00000000-0000-4000-8000-000000000002",
                "00000000-0000-4000-8000-000000000003",
                "00000000-0000-4000-8000-000000000004",
                1_893_456_000L,
                "AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE",
                recoveryKeyId,
                encodedPublicKey);
    }

    private static byte[] sign(java.security.PrivateKey privateKey, byte[] message) throws Exception {
        Signature signer = Signature.getInstance("Ed25519");
        signer.initSign(privateKey);
        signer.update(message);
        return signer.sign();
    }

    private static byte[] rawPublicKey(byte[] encodedKey) {
        return Arrays.copyOfRange(encodedKey, encodedKey.length - 32, encodedKey.length);
    }
}
