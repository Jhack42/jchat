package org.benchmark.auth;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SmtpSecretCipherTest {
    @TempDir
    Path tempDir;

    @Test
    void encryptsAndAuthenticatesSmtpPassword() {
        SmtpSecretCipher cipher = new SmtpSecretCipher();
        cipher.encodedKey = Optional.of(Base64.getEncoder().encodeToString(new byte[32]));
        String password = "smtp-app-password";

        String encrypted = cipher.encrypt(password);

        assertNotEquals(password, encrypted);
        assertEquals(password, cipher.decrypt(encrypted));

        byte[] tampered = Base64.getDecoder().decode(encrypted);
        tampered[tampered.length - 1] ^= 1;
        assertThrows(IllegalStateException.class,
                () -> cipher.decrypt(Base64.getEncoder().encodeToString(tampered)));
    }

    @Test
    void requiresAnIndependentEncryptionKey() {
        SmtpSecretCipher cipher = new SmtpSecretCipher();

        assertThrows(IllegalStateException.class, () -> cipher.encrypt("smtp-app-password"));
    }

    @Test
    void treatsAnEmptyEncryptionKeyAsUnconfigured() {
        SmtpSecretCipher cipher = new SmtpSecretCipher();
        cipher.encodedKey = Optional.of("");

        assertThrows(IllegalStateException.class, () -> cipher.encrypt("smtp-app-password"));
    }

    @Test
    void createsAndReusesPersistentDevelopmentKey() throws IOException {
        Path keyFile = tempDir.resolve("smtp-encryption.key");

        String firstKey = SmtpSecretCipher.loadOrCreateDevelopmentKey(keyFile);
        String secondKey = SmtpSecretCipher.loadOrCreateDevelopmentKey(keyFile);

        assertEquals(firstKey, secondKey);
        assertEquals(32, Base64.getDecoder().decode(firstKey).length);
    }
}
