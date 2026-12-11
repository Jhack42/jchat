package org.benchmark.identity;

import org.junit.jupiter.api.Test;

import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertFalse;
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
}
