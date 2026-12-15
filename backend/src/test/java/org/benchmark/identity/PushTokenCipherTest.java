package org.benchmark.identity;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.Base64;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class PushTokenCipherTest {
    @Test
    void encryptsAndDecryptsFcmTokensWithoutReturningPlaintext() throws Exception {
        PushTokenCipher cipher = new PushTokenCipher();
        set(cipher, "configuredKey", Optional.of(
                Base64.getEncoder().encodeToString(new byte[32])));
        set(cipher, "fallbackKey", Optional.empty());

        byte[] encrypted = cipher.encrypt("fcm-token");

        assertFalse(new String(encrypted).contains("fcm-token"));
        assertEquals("fcm-token", cipher.decrypt(encrypted));
    }

    private static void set(PushTokenCipher cipher, String fieldName, Object value)
            throws Exception {
        Field field = PushTokenCipher.class.getDeclaredField(fieldName);
        field.setAccessible(true);
        field.set(cipher, value);
    }
}
