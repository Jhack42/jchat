package org.benchmark.backup;

import jakarta.enterprise.context.ApplicationScoped;

import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;

@ApplicationScoped
public class ConfigurationBackupCrypto {
    public static final String FORMAT = "jchat-configuration-backup";
    public static final int VERSION = 1;
    private static final int ITERATIONS = 310_000;
    private static final int MIN_ITERATIONS = 200_000;
    private static final int MAX_ITERATIONS = 1_000_000;
    private static final int SALT_LENGTH = 16;
    private static final int NONCE_LENGTH = 12;
    private static final int TAG_LENGTH_BITS = 128;
    private static final int MAX_PLAINTEXT_BYTES = 60 * 1024 * 1024;
    private static final int MAX_CIPHERTEXT_BYTES = MAX_PLAINTEXT_BYTES + 16;
    private static final SecureRandom RANDOM = new SecureRandom();

    public record EncryptedArchive(
            String format,
            int version,
            int iterations,
            String salt,
            String nonce,
            String ciphertext) {
    }

    public static final class BackupException extends RuntimeException {
        private final int status;

        public BackupException(int status, String message) {
            super(message);
            this.status = status;
        }

        public BackupException(int status, String message, Throwable cause) {
            super(message, cause);
            this.status = status;
        }

        public int status() {
            return status;
        }
    }

    public EncryptedArchive encrypt(byte[] plaintext, String password) {
        validatePassword(password);
        if (plaintext == null || plaintext.length == 0 || plaintext.length > MAX_PLAINTEXT_BYTES) {
            throw new BackupException(413, "El respaldo supera el tamaño permitido.");
        }
        byte[] salt = new byte[SALT_LENGTH];
        byte[] nonce = new byte[NONCE_LENGTH];
        RANDOM.nextBytes(salt);
        RANDOM.nextBytes(nonce);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(
                    Cipher.ENCRYPT_MODE,
                    deriveKey(password, salt, ITERATIONS),
                    new GCMParameterSpec(TAG_LENGTH_BITS, nonce));
            cipher.updateAAD(additionalData(VERSION, ITERATIONS, salt, nonce));
            byte[] encrypted = cipher.doFinal(plaintext);
            return new EncryptedArchive(
                    FORMAT,
                    VERSION,
                    ITERATIONS,
                    encode(salt),
                    encode(nonce),
                    encode(encrypted));
        } catch (GeneralSecurityException exception) {
            throw new BackupException(500, "No se pudo cifrar el respaldo.", exception);
        }
    }

    public byte[] decrypt(EncryptedArchive archive, String password) {
        validatePassword(password);
        if (archive == null
                || !FORMAT.equals(archive.format())
                || archive.version() != VERSION
                || archive.iterations() < MIN_ITERATIONS
                || archive.iterations() > MAX_ITERATIONS
                || archive.salt() == null
                || archive.salt().length() != 22
                || archive.nonce() == null
                || archive.nonce().length() != 16
                || archive.ciphertext() == null
                || archive.ciphertext().length() > ((MAX_CIPHERTEXT_BYTES + 2L) / 3L) * 4L) {
            throw new BackupException(400, "El archivo no es un respaldo de JChat compatible.");
        }

        byte[] salt = decode(archive.salt());
        byte[] nonce = decode(archive.nonce());
        byte[] ciphertext = decode(archive.ciphertext());
        if (salt.length != SALT_LENGTH
                || nonce.length != NONCE_LENGTH
                || ciphertext.length < 16
                || ciphertext.length > MAX_CIPHERTEXT_BYTES) {
            throw new BackupException(400, "El archivo de respaldo está dañado o excede el límite.");
        }

        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(
                    Cipher.DECRYPT_MODE,
                    deriveKey(password, salt, archive.iterations()),
                    new GCMParameterSpec(TAG_LENGTH_BITS, nonce));
            cipher.updateAAD(additionalData(archive.version(), archive.iterations(), salt, nonce));
            return cipher.doFinal(ciphertext);
        } catch (AEADBadTagException exception) {
            throw new BackupException(400, "La contraseña es incorrecta o el archivo fue alterado.");
        } catch (GeneralSecurityException exception) {
            throw new BackupException(400, "No se pudo descifrar el archivo de respaldo.", exception);
        }
    }

    private static SecretKeySpec deriveKey(String password, byte[] salt, int iterations)
            throws GeneralSecurityException {
        PBEKeySpec keySpec = new PBEKeySpec(password.toCharArray(), salt, iterations, 256);
        try {
            byte[] key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                    .generateSecret(keySpec)
                    .getEncoded();
            return new SecretKeySpec(key, "AES");
        } finally {
            keySpec.clearPassword();
        }
    }

    private static byte[] additionalData(int version, int iterations, byte[] salt, byte[] nonce) {
        String metadata = FORMAT + "\n" + version + "\n" + iterations + "\n"
                + encode(salt) + "\n" + encode(nonce);
        return metadata.getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    private static void validatePassword(String password) {
        if (password == null || password.length() < 12 || password.length() > 1024) {
            throw new BackupException(400, "La contraseña del respaldo debe tener entre 12 y 1024 caracteres.");
        }
    }

    private static String encode(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static byte[] decode(String value) {
        try {
            return Base64.getUrlDecoder().decode(value);
        } catch (IllegalArgumentException exception) {
            throw new BackupException(400, "El archivo de respaldo contiene datos inválidos.", exception);
        }
    }
}
