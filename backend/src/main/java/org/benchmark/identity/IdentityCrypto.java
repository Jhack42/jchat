package org.benchmark.identity;

import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.SignatureException;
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
        if (key.length != 32 || !encode(key).equals(encoded)) {
            throw new IllegalArgumentException("La clave pública Ed25519 debe tener 32 bytes");
        }
        return key;
    }

    public static byte[] decodeSignature(String encoded) {
        if (encoded == null || encoded.isBlank()) {
            throw new IllegalArgumentException("La firma es obligatoria");
        }
        byte[] signature = Base64.getUrlDecoder().decode(encoded);
        if (signature.length != 64 || !encode(signature).equals(encoded)) {
            throw new IllegalArgumentException("La firma Ed25519 debe tener 64 bytes");
        }
        return signature;
    }

    public static byte[] decodeNonce(String encoded) {
        if (encoded == null || encoded.isBlank()) {
            throw new IllegalArgumentException("El desafío es obligatorio");
        }
        byte[] nonce = Base64.getUrlDecoder().decode(encoded);
        if (nonce.length != 32 || !encode(nonce).equals(encoded)) {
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

    public static String identityRef(byte[] rawPublicKey) throws Exception {
        if (rawPublicKey == null || rawPublicKey.length != 32) {
            throw new IllegalArgumentException("La clave pública Ed25519 debe tener 32 bytes");
        }
        return "jchat:identity:v1:ed25519-sha256:" + encode(sha256(rawPublicKey));
    }

    public static String recoveryKeyId(byte[] rawPublicKey) throws Exception {
        if (rawPublicKey == null || rawPublicKey.length != 32) {
            throw new IllegalArgumentException("La clave pública Ed25519 debe tener 32 bytes");
        }
        byte[] domain = "JCHAT:RECOVERY-KEY-ID:V1\0".getBytes(StandardCharsets.US_ASCII);
        byte[] input = Arrays.copyOf(domain, domain.length + rawPublicKey.length);
        System.arraycopy(rawPublicKey, 0, input, domain.length, rawPublicKey.length);
        try {
            return "rk1:" + encode(sha256(input));
        } finally {
            Arrays.fill(domain, (byte) 0);
            Arrays.fill(input, (byte) 0);
        }
    }

    public static String identityKeyId(byte[] rawPublicKey) throws Exception {
        if (rawPublicKey == null || rawPublicKey.length != 32) {
            throw new IllegalArgumentException("La clave pública Ed25519 debe tener 32 bytes");
        }
        byte[] domain = "JCHAT:IDENTITY-KEY-ID:V1\0".getBytes(StandardCharsets.US_ASCII);
        byte[] input = Arrays.copyOf(domain, domain.length + rawPublicKey.length);
        System.arraycopy(rawPublicKey, 0, input, domain.length, rawPublicKey.length);
        try {
            return "ik1:" + encode(sha256(input));
        } finally {
            Arrays.fill(domain, (byte) 0);
            Arrays.fill(input, (byte) 0);
        }
    }

    public static byte[] recoveryRegistrationContext(
            String operation,
            String challengeId,
            long userId,
            String sessionId,
            String identityRef,
            String identityId,
            String deviceId,
            String serverId,
            long expiresAt,
            String nonce,
            String keyId,
            String encodedPublicKey) {
        if (!"REGISTER_RECOVERY_KEY".equals(operation)
                && !"REVOKE_RECOVERY_KEY".equals(operation)) {
            throw new IllegalArgumentException("Operación de desafío de recuperación no válida");
        }
        return message("JCHAT_IDENTITY_CHALLENGE_V1\n"
                + "operation=" + canonicalText(operation) + "\n"
                + "challenge_id=" + canonicalText(challengeId) + "\n"
                + "user_id=" + userId + "\n"
                + "session_id=" + canonicalText(sessionId) + "\n"
                + "identity_ref=" + canonicalText(identityRef) + "\n"
                + "identity_id=" + canonicalText(identityId) + "\n"
                + "device_id=" + canonicalText(deviceId) + "\n"
                + "server_id=" + canonicalText(serverId) + "\n"
                + "expires_at=" + expiresAt + "\n"
                + "nonce=" + canonicalText(nonce) + "\n"
                + "recovery_key_id=" + canonicalText(keyId) + "\n"
                + "recovery_public_key=" + canonicalText(encodedPublicKey) + "\n");
    }

    public static byte[] recoveryProofMessage(byte[] context) {
        return domainMessage("JCHAT:RECOVERY:PROOF:V1\0", context);
    }

    public static byte[] recoveryAuthorizationMessage(byte[] context) {
        return domainMessage("JCHAT:IDENTITY:RECOVERY-KEY-AUTHORIZATION:V1\0", context);
    }

    public static byte[] recoveryDeviceMessage(byte[] context) {
        return domainMessage("JCHAT:DEVICE:RECOVERY-KEY-REGISTRATION:V1\0", context);
    }

    public static byte[] sessionBindingContext(
            String challengeId,
            long userId,
            String sessionId,
            String identityRef,
            String identityId,
            String deviceId,
            String serverId,
            long expiresAt,
            String nonce) {
        return message("JCHAT_IDENTITY_CHALLENGE_V1\n"
                + "operation=BIND_REST_SESSION\n"
                + "challenge_id=" + canonicalText(challengeId) + "\n"
                + "user_id=" + userId + "\n"
                + "session_id=" + canonicalText(sessionId) + "\n"
                + "identity_ref=" + canonicalText(identityRef) + "\n"
                + "identity_id=" + canonicalText(identityId) + "\n"
                + "device_id=" + canonicalText(deviceId) + "\n"
                + "server_id=" + canonicalText(serverId) + "\n"
                + "expires_at=" + expiresAt + "\n"
                + "nonce=" + canonicalText(nonce) + "\n");
    }

    public static byte[] identitySessionBindingMessage(byte[] context) {
        return domainMessage("JCHAT:IDENTITY:REST-SESSION-BIND:V1\0", context);
    }

    public static byte[] deviceSessionBindingMessage(byte[] context) {
        return domainMessage("JCHAT:DEVICE:REST-SESSION-BIND:V1\0", context);
    }

    public static byte[] identityBootstrapMessage(
            long userId,
            String identityId,
            String challengeId,
            String nonce,
            String identityPublicKey,
            String devicePublicKey,
            String deviceId,
            String encryptionPublicKey,
            String serverId,
            long expiresAt) {
        return message("JCHAT_IDENTITY_BOOTSTRAP_V2\n"
                + "user_id=" + userId + "\n"
                + "identity_id=" + canonicalText(identityId) + "\n"
                + "challenge_id=" + canonicalText(challengeId) + "\n"
                + "nonce=" + canonicalText(nonce) + "\n"
                + "identity_public_key=" + canonicalText(identityPublicKey) + "\n"
                + "device_public_key=" + canonicalText(devicePublicKey) + "\n"
                + "device_id=" + canonicalText(deviceId) + "\n"
                + "device_encryption_public_key=" + canonicalOptionalText(encryptionPublicKey) + "\n"
                + "server_id=" + canonicalText(serverId) + "\n"
                + "expires_at=" + expiresAt + "\n");
    }

    public static byte[] webDeviceRegistrationMessage(
            long userId,
            String identityId,
            String sessionId,
            String challengeId,
            String deviceId,
            String serverId,
            long expiresAt,
            String nonce,
            String devicePublicKey) {
        return message("JCHAT_WEB_DEVICE_REGISTER_V1\n"
                + "user_id=" + userId + "\n"
                + "identity_id=" + canonicalText(identityId) + "\n"
                + "session_id=" + canonicalText(sessionId) + "\n"
                + "challenge_id=" + canonicalText(challengeId) + "\n"
                + "device_id=" + canonicalText(deviceId) + "\n"
                + "server_id=" + canonicalText(serverId) + "\n"
                + "expires_at=" + expiresAt + "\n"
                + "nonce=" + canonicalText(nonce) + "\n"
                + "device_public_key=" + canonicalText(devicePublicKey) + "\n");
    }

    public static boolean verify(byte[] rawPublicKey, byte[] payload, byte[] signatureBytes) throws Exception {
        if (rawPublicKey == null || rawPublicKey.length != 32
                || payload == null || signatureBytes == null || signatureBytes.length != 64) {
            return false;
        }
        byte[] encodedKey = Arrays.copyOf(ED25519_SPKI_PREFIX,
                ED25519_SPKI_PREFIX.length + rawPublicKey.length);
        System.arraycopy(rawPublicKey, 0, encodedKey, ED25519_SPKI_PREFIX.length, rawPublicKey.length);
        var publicKey = KeyFactory.getInstance("Ed25519")
                .generatePublic(new X509EncodedKeySpec(encodedKey));
        Signature verifier = Signature.getInstance("Ed25519");
        verifier.initVerify(publicKey);
        verifier.update(payload);
        try {
            return verifier.verify(signatureBytes);
        } catch (SignatureException invalidSignature) {
            return false;
        }
    }

    public static byte[] message(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] domainMessage(String domain, byte[] context) {
        if (context == null || context.length == 0) {
            throw new IllegalArgumentException("El contexto firmado es obligatorio");
        }
        byte[] prefix = domain.getBytes(StandardCharsets.US_ASCII);
        byte[] result = Arrays.copyOf(prefix, prefix.length + context.length);
        System.arraycopy(context, 0, result, prefix.length, context.length);
        Arrays.fill(prefix, (byte) 0);
        return result;
    }

    private static String canonicalText(String value) {
        if (value == null || !value.matches("[A-Za-z0-9._:/-]+")) {
            throw new IllegalArgumentException("Campo canónico inválido");
        }
        return value;
    }

    private static String canonicalOptionalText(String value) {
        return value == null || value.isEmpty() ? "" : canonicalText(value);
    }
}
