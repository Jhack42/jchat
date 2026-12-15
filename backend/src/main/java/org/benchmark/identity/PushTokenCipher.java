package org.benchmark.identity;

import jakarta.enterprise.context.ApplicationScoped;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.Optional;

@ApplicationScoped
public class PushTokenCipher {
    private static final int NONCE_LENGTH = 12;
    private static final int TAG_LENGTH_BITS = 128;
    private static final SecureRandom RANDOM = new SecureRandom();

    @ConfigProperty(name = "push.token-encryption-key")
    Optional<String> configuredKey = Optional.empty();

    @ConfigProperty(name = "auth.smtp-encryption-key")
    Optional<String> fallbackKey = Optional.empty();

    public byte[] encrypt(String token) {
        byte[] nonce = new byte[NONCE_LENGTH];
        RANDOM.nextBytes(nonce);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key(), new GCMParameterSpec(TAG_LENGTH_BITS, nonce));
            byte[] ciphertext = cipher.doFinal(token.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            byte[] result = Arrays.copyOf(nonce, nonce.length + ciphertext.length);
            System.arraycopy(ciphertext, 0, result, nonce.length, ciphertext.length);
            return result;
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("No se pudo cifrar el token FCM.", exception);
        }
    }

    public String decrypt(byte[] encrypted) {
        if (encrypted.length <= NONCE_LENGTH) {
            throw new IllegalStateException("El token FCM cifrado no es válido.");
        }
        try {
            byte[] nonce = Arrays.copyOfRange(encrypted, 0, NONCE_LENGTH);
            byte[] ciphertext = Arrays.copyOfRange(encrypted, NONCE_LENGTH, encrypted.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(TAG_LENGTH_BITS, nonce));
            return new String(cipher.doFinal(ciphertext), java.nio.charset.StandardCharsets.UTF_8);
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("No se pudo descifrar el token FCM.", exception);
        }
    }

    private SecretKeySpec key() {
        String encoded = configuredKey
                .filter(value -> !value.isBlank())
                .or(() -> fallbackKey.filter(value -> !value.isBlank()))
                .orElseThrow(() -> new IllegalStateException(
                        "Configura PUSH_TOKEN_ENCRYPTION_KEY o SMTP_CONFIG_ENCRYPTION_KEY."));
        try {
            byte[] decoded = Base64.getDecoder().decode(encoded.trim());
            if (decoded.length != 32) {
                throw new IllegalStateException("La clave de cifrado FCM debe decodificar a 32 bytes.");
            }
            return new SecretKeySpec(decoded, "AES");
        } catch (IllegalArgumentException exception) {
            throw new IllegalStateException("La clave de cifrado FCM debe ser Base64 válido.", exception);
        }
    }
}
