package org.benchmark.auth;

import jakarta.enterprise.context.ApplicationScoped;
import io.quarkus.runtime.LaunchMode;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;

@ApplicationScoped
public class SmtpSecretCipher {
    private static final int NONCE_LENGTH = 12;
    private static final int TAG_LENGTH_BITS = 128;
    private static final SecureRandom RANDOM = new SecureRandom();

    @ConfigProperty(name = "auth.smtp-encryption-key")
    Optional<String> encodedKey = Optional.empty();

    public String encrypt(String plaintext) {
        byte[] nonce = new byte[NONCE_LENGTH];
        RANDOM.nextBytes(nonce);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key(), new GCMParameterSpec(TAG_LENGTH_BITS, nonce));
            byte[] encrypted = cipher.doFinal(plaintext.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            byte[] result = new byte[nonce.length + encrypted.length];
            System.arraycopy(nonce, 0, result, 0, nonce.length);
            System.arraycopy(encrypted, 0, result, nonce.length, encrypted.length);
            return Base64.getEncoder().encodeToString(result);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("No se pudo cifrar la contraseña SMTP.", e);
        }
    }

    public String decrypt(String ciphertext) {
        try {
            byte[] value = Base64.getDecoder().decode(ciphertext);
            if (value.length <= NONCE_LENGTH) {
                throw new IllegalArgumentException("Invalid SMTP ciphertext");
            }
            byte[] nonce = java.util.Arrays.copyOfRange(value, 0, NONCE_LENGTH);
            byte[] encrypted = java.util.Arrays.copyOfRange(value, NONCE_LENGTH, value.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(TAG_LENGTH_BITS, nonce));
            return new String(cipher.doFinal(encrypted), java.nio.charset.StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IllegalStateException(
                    "No se pudo descifrar la contraseña SMTP. Verifica SMTP_CONFIG_ENCRYPTION_KEY.", e);
        }
    }

    private SecretKeySpec key() {
        String configuredKey = encodedKey.filter(value -> !value.isBlank())
                .orElseGet(this::developmentKey);
        try {
            byte[] decoded = Base64.getDecoder().decode(configuredKey.trim());
            if (decoded.length != 32) {
                throw new IllegalStateException("SMTP_CONFIG_ENCRYPTION_KEY debe decodificar a 32 bytes.");
            }
            return new SecretKeySpec(decoded, "AES");
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("SMTP_CONFIG_ENCRYPTION_KEY debe ser Base64 válido.", e);
        }
    }

    private String developmentKey() {
        if (LaunchMode.current() != LaunchMode.DEVELOPMENT) {
            throw new IllegalStateException(
                    "Configura SMTP_CONFIG_ENCRYPTION_KEY para guardar credenciales SMTP.");
        }

        Path keyFile = Path.of(System.getProperty("user.home"), ".config",
                "quarkus-java-native", "smtp-encryption.key");
        try {
            return loadOrCreateDevelopmentKey(keyFile);
        } catch (IOException e) {
            throw new IllegalStateException(
                    "No se pudo cargar la clave SMTP de desarrollo desde " + keyFile
                            + "; revisa sus permisos o configura SMTP_CONFIG_ENCRYPTION_KEY.",
                    e);
        }
    }

    static String loadOrCreateDevelopmentKey(Path keyFile) throws IOException {
        Path parent = keyFile.getParent();
        if (parent == null) {
            throw new IOException("Development SMTP key path must have a parent directory");
        }
        Files.createDirectories(parent);

        try {
            byte[] generated = new byte[32];
            RANDOM.nextBytes(generated);
            String value = Base64.getEncoder().encodeToString(generated);
            EnumSet<StandardOpenOption> options =
                    EnumSet.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            SeekableByteChannel channel;
            if (Files.getFileStore(parent).supportsFileAttributeView("posix")) {
                Set<java.nio.file.attribute.PosixFilePermission> permissions =
                        PosixFilePermissions.fromString("rw-------");
                channel = Files.newByteChannel(keyFile, options,
                        PosixFilePermissions.asFileAttribute(permissions));
            } else {
                channel = Files.newByteChannel(keyFile, options);
            }
            try (channel) {
                ByteBuffer buffer = ByteBuffer.wrap(value.getBytes(StandardCharsets.UTF_8));
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
            }
            return value;
        } catch (FileAlreadyExistsException e) {
            if (!Files.isRegularFile(keyFile, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("Development SMTP key must be a regular file, not a symlink", e);
            }
            if (Files.getFileStore(keyFile).supportsFileAttributeView("posix")) {
                Set<java.nio.file.attribute.PosixFilePermission> permissions =
                        Files.getPosixFilePermissions(keyFile, LinkOption.NOFOLLOW_LINKS);
                if (!PosixFilePermissions.toString(permissions).equals("rw-------")) {
                    throw new IOException("Development SMTP key permissions must be 600");
                }
            }
            String value = Files.readString(keyFile, StandardCharsets.UTF_8).trim();
            try {
                if (Base64.getDecoder().decode(value).length != 32) {
                    throw new IOException("Development SMTP key must decode to 32 bytes");
                }
            } catch (IllegalArgumentException invalidKey) {
                throw new IOException("Development SMTP key must be valid Base64", invalidKey);
            }
            return value;
        }
    }
}
