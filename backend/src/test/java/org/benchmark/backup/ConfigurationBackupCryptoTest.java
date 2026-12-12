package org.benchmark.backup;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ConfigurationBackupCryptoTest {
    private final ConfigurationBackupCrypto crypto = new ConfigurationBackupCrypto();

    @Test
    void encryptsAndAuthenticatesTheBackup() {
        byte[] plain = "{\"users\":[]}".getBytes(StandardCharsets.UTF_8);
        var archive = crypto.encrypt(plain, "backup-password-123");

        assertArrayEquals(plain, crypto.decrypt(archive, "backup-password-123"));
        assertThrows(
                ConfigurationBackupCrypto.BackupException.class,
                () -> crypto.decrypt(archive, "another-password-123"));
    }

    @Test
    void rejectsModifiedArchiveMetadataAndWeakPasswords() {
        var archive = crypto.encrypt("backup".getBytes(StandardCharsets.UTF_8), "backup-password-123");
        var changed = new ConfigurationBackupCrypto.EncryptedArchive(
                archive.format(),
                archive.version(),
                archive.iterations() - 1,
                archive.salt(),
                archive.nonce(),
                archive.ciphertext());

        assertThrows(
                ConfigurationBackupCrypto.BackupException.class,
                () -> crypto.decrypt(changed, "backup-password-123"));
        ConfigurationBackupCrypto.BackupException weakPassword = assertThrows(
                ConfigurationBackupCrypto.BackupException.class,
                () -> crypto.encrypt("backup".getBytes(StandardCharsets.UTF_8), "short"));
        assertEquals(400, weakPassword.status());
    }
}
