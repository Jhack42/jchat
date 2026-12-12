package org.benchmark.identity;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Base64;
import java.util.List;

@ApplicationScoped
public class FederationServerSigningService {
    @Inject
    EntityManager entityManager;

    @ConfigProperty(name = "federation.signing.private-key-path", defaultValue = "__not_configured__")
    String privateKeyPath;

    public record SignedValue(String serverId, String keyId, byte[] signature) {
    }

    public String privateKeyForBackup(String serverId, byte[] publicKey) {
        Path path = configuredPrivateKeyPath();
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(path)) {
            throw new IllegalStateException("No se encontró el archivo de clave privada configurado.");
        }
        try {
            if (Files.size(path) > 16_384) {
                throw new IllegalStateException("El archivo de clave privada configurado supera el tamaño permitido.");
            }
            String pem = Files.readString(path, StandardCharsets.UTF_8);
            if (!privateKeyMatches(pem, serverId, publicKey)) {
                throw new IllegalStateException(
                        "La clave privada configurada no corresponde a la identidad del servidor.");
            }
            return pem;
        } catch (IllegalStateException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new IllegalStateException("No se pudo leer la clave privada de federación.", exception);
        }
    }

    public boolean configuredPrivateKeyMatches(String serverId, byte[] publicKey) {
        if (privateKeyPath == null || privateKeyPath.isBlank()
                || "__not_configured__".equals(privateKeyPath)) {
            return false;
        }
        Path path = configuredPrivateKeyPath();
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(path)) {
            return false;
        }
        try {
            if (Files.size(path) > 16_384) return false;
            return privateKeyMatches(Files.readString(path, StandardCharsets.UTF_8), serverId, publicKey);
        } catch (Exception exception) {
            throw new IllegalStateException("No se pudo validar la clave privada de federación.", exception);
        }
    }

    public Path stagePrivateKey(String pem, String serverId, byte[] publicKey) {
        if (pem == null || pem.length() > 16_384 || !privateKeyMatches(pem, serverId, publicKey)) {
            throw new IllegalArgumentException(
                    "La clave privada del respaldo no corresponde a la identidad del servidor.");
        }
        Path target = configuredPrivateKeyPath();
        Path parent = target.getParent();
        if (parent == null) {
            throw new IllegalStateException("La ruta de la clave privada debe incluir una carpeta.");
        }
        try {
            Files.createDirectories(parent);
            if (Files.isSymbolicLink(target)) {
                throw new IllegalStateException("La ruta de la clave privada no puede ser un enlace simbólico.");
            }
            Path staged = Files.createTempFile(parent, ".jchat-signing-key-", ".tmp");
            try {
                Files.writeString(staged, pem, StandardCharsets.UTF_8);
                try {
                    Files.setPosixFilePermissions(
                            staged, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
                } catch (UnsupportedOperationException ignored) {
                    // Windows does not expose POSIX permissions.
                }
                return staged;
            } catch (Exception exception) {
                Files.deleteIfExists(staged);
                throw exception;
            }
        } catch (IllegalStateException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new IllegalStateException("No se pudo preparar la clave privada de federación.", exception);
        }
    }

    public void activateStagedPrivateKey(Path staged) {
        Path target = configuredPrivateKeyPath();
        if (Files.isSymbolicLink(target)) {
            throw new IllegalStateException("La ruta de la clave privada no puede ser un enlace simbólico.");
        }
        try {
            try {
                Files.move(staged, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException exception) {
                Files.move(staged, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception exception) {
            throw new IllegalStateException("No se pudo instalar la clave privada restaurada.", exception);
        }
    }

    public void discardStagedPrivateKey(Path staged) {
        if (staged == null) return;
        try {
            Files.deleteIfExists(staged);
        } catch (Exception exception) {
            throw new IllegalStateException("No se pudo eliminar el archivo temporal de la clave privada.", exception);
        }
    }

    @Transactional
    public String localServerId() {
        @SuppressWarnings("unchecked")
        List<Object[]> rows = entityManager.createNativeQuery(
                        "SELECT servidor_id, federacion_habilitada "
                                + "FROM public.servidor_instancia WHERE instancia_unica = TRUE")
                .getResultList();
        if (rows.isEmpty()) {
            throw new IllegalStateException("Falta configurar la identidad de este servidor.");
        }
        if (!Boolean.TRUE.equals(rows.get(0)[1])) {
            throw new IllegalStateException("La federación está deshabilitada en este servidor.");
        }
        return rows.get(0)[0].toString();
    }

    @Transactional
    public SignedValue sign(String domain, byte[] canonicalPayload) {
        @SuppressWarnings("unchecked")
        List<Object[]> rows = entityManager.createNativeQuery(
                        "SELECT servidor_id, clave_publica_firma, identificador_clave_actual, federacion_habilitada "
                                + "FROM public.servidor_instancia WHERE instancia_unica = TRUE")
                .getResultList();
        if (rows.isEmpty()) {
            throw new IllegalStateException("Falta configurar la identidad de este servidor.");
        }
        Object[] local = rows.get(0);
        if (!Boolean.TRUE.equals(local[3])) {
            throw new IllegalStateException("La federación está deshabilitada en este servidor.");
        }
        String keyId = local[2] == null ? null : local[2].toString();
        if (keyId == null || keyId.isBlank()) {
            throw new IllegalStateException("Falta configurar la clave pública de firma del servidor.");
        }
        if (privateKeyPath == null || privateKeyPath.isBlank()
                || "__not_configured__".equals(privateKeyPath)) {
            throw new IllegalStateException("Configura FEDERATION_SIGNING_PRIVATE_KEY_PATH.");
        }

        try {
            String pem = Files.readString(Path.of(privateKeyPath));
            PrivateKey privateKey = parsePrivateKey(pem);
            byte[] publicKey = (byte[]) local[1];
            byte[] proof = "JCHAT_SERVER_SIGNING_KEY_CHECK_V1\n"
                    .concat(local[0].toString()).getBytes(StandardCharsets.UTF_8);
            Signature signer = Signature.getInstance("Ed25519");
            signer.initSign(privateKey);
            signer.update(proof);
            byte[] proofSignature = signer.sign();
            if (!IdentityCrypto.verify(publicKey, proof, proofSignature)) {
                throw new IllegalStateException(
                        "La clave privada configurada no corresponde a la clave pública activa del servidor.");
            }

            signer.initSign(privateKey);
            signer.update(domain.getBytes(StandardCharsets.UTF_8));
            signer.update(canonicalPayload);
            return new SignedValue(local[0].toString(), keyId, signer.sign());
        } catch (IllegalStateException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new IllegalStateException("No se pudo firmar el evento de federación.", exception);
        }
    }

    private Path configuredPrivateKeyPath() {
        if (privateKeyPath == null || privateKeyPath.isBlank()
                || "__not_configured__".equals(privateKeyPath)) {
            throw new IllegalStateException("Configura FEDERATION_SIGNING_PRIVATE_KEY_PATH.");
        }
        return Path.of(privateKeyPath).toAbsolutePath().normalize();
    }

    private static boolean privateKeyMatches(String pem, String serverId, byte[] publicKey) {
        if (pem == null || serverId == null || publicKey == null || publicKey.length != 32) {
            return false;
        }
        try {
            PrivateKey privateKey = parsePrivateKey(pem);
            byte[] proof = ("JCHAT_SERVER_SIGNING_KEY_CHECK_V1\n" + serverId).getBytes(StandardCharsets.UTF_8);
            Signature signer = Signature.getInstance("Ed25519");
            signer.initSign(privateKey);
            signer.update(proof);
            return IdentityCrypto.verify(publicKey, proof, signer.sign());
        } catch (Exception exception) {
            return false;
        }
    }

    private static PrivateKey parsePrivateKey(String pem) throws Exception {
        String encoded = pem.replace("-----BEGIN PRIVATE KEY-----", "")
                .replace("-----END PRIVATE KEY-----", "")
                .replaceAll("\\s", "");
        return KeyFactory.getInstance("Ed25519")
                .generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(encoded)));
    }
}
