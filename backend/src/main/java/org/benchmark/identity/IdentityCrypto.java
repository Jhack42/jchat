package org.benchmark.identity;

import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;

public final class IdentityCrypto {
    private static final byte[] ED25519_SPKI_PREFIX = {
            0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00
    };

    private IdentityCrypto() {
    }

    public static byte[] decodeKey(String encoded) {
        if (encoded == null || encoded.isBlank()) {
            throw new IllegalArgumentException("La clave pública es obligatoria");
        }
        byte[] key = Base64.getUrlDecoder().decode(encoded);
        if (key.length != 32) {
            throw new IllegalArgumentException("La clave pública Ed25519 debe tener 32 bytes");
        }
        return key;
    }

    public static byte[] decodeSignature(String encoded) {
        if (encoded == null || encoded.isBlank()) {
            throw new IllegalArgumentException("La firma es obligatoria");
        }
        byte[] signature = Base64.getUrlDecoder().decode(encoded);
        if (signature.length != 64) {
            throw new IllegalArgumentException("La firma Ed25519 debe tener 64 bytes");
        }
        return signature;
    }

    public static byte[] decodeNonce(String encoded) {
        if (encoded == null || encoded.isBlank()) {
            throw new IllegalArgumentException("El desafío es obligatorio");
        }
        byte[] nonce = Base64.getUrlDecoder().decode(encoded);
        if (nonce.length != 32) {
            throw new IllegalArgumentException("El desafío debe tener 32 bytes");
        }
        return nonce;
    }

    public static String encode(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public static byte[] sha256(byte[] input) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(input);
    }

    public static boolean verify(byte[] rawPublicKey, byte[] payload, byte[] signatureBytes) throws Exception {
        byte[] encodedKey = Arrays.copyOf(ED25519_SPKI_PREFIX,
                ED25519_SPKI_PREFIX.length + rawPublicKey.length);
        System.arraycopy(rawPublicKey, 0, encodedKey, ED25519_SPKI_PREFIX.length, rawPublicKey.length);
        var publicKey = KeyFactory.getInstance("Ed25519")
                .generatePublic(new X509EncodedKeySpec(encodedKey));
        Signature verifier = Signature.getInstance("Ed25519");
        verifier.initVerify(publicKey);
        verifier.update(payload);
        return verifier.verify(signatureBytes);
    }

    public static byte[] message(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }
}
