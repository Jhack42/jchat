package org.benchmark.identity;

import jakarta.annotation.PostConstruct;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.security.interfaces.RSAPrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@ApplicationScoped
public class RealtimeJwtService {
    private static final long TOKEN_TTL_SECONDS = 300;
    private static final int RSA_KEY_BITS = 3072;
    private static final String AUDIENCE = "jchat-realtime";
    private static final String UNCONFIGURED_KEY_PATH = "__not_configured__";

    @Inject
    ObjectMapper objectMapper;

    @ConfigProperty(name = "realtime.jwt.private-key-path", defaultValue = UNCONFIGURED_KEY_PATH)
    String privateKeyPath;

    @ConfigProperty(name = "realtime.jwt.public-key-path", defaultValue = UNCONFIGURED_KEY_PATH)
    String publicKeyPath;

    @ConfigProperty(name = "realtime.jwt.issuer", defaultValue = "quarkus-java-native")
    String issuer;

    @ConfigProperty(name = "realtime.jwt.key-id", defaultValue = "realtime-rsa-1")
    String keyId;

    private PrivateKey privateKey;
    private RSAPublicKey publicKey;

    public record KeyStatus(
            boolean configured,
            boolean generated,
            boolean restartRequired,
            String keyId) {
    }

    public static final class KeyGenerationException extends RuntimeException {
        private final int status;

        public KeyGenerationException(int status, String message) {
            super(message);
            this.status = status;
        }

        public int status() {
            return status;
        }
    }

    @PostConstruct
    void loadKeys() {
        boolean hasPrivateKeyPath = isConfiguredKeyPath(privateKeyPath);
        boolean hasPublicKeyPath = isConfiguredKeyPath(publicKeyPath);
        if (!hasPrivateKeyPath && !hasPublicKeyPath) {
            KeyPaths paths = defaultKeyPaths();
            boolean hasPrivateKey = Files.isRegularFile(paths.privateKey(), LinkOption.NOFOLLOW_LINKS);
            boolean hasPublicKey = Files.isRegularFile(paths.publicKey(), LinkOption.NOFOLLOW_LINKS);
            if (hasPrivateKey && hasPublicKey) {
                loadKeyPair(paths);
            }
            return;
        }
        if (hasPrivateKeyPath != hasPublicKeyPath) {
            throw new IllegalStateException("Configure both REALTIME_JWT_PRIVATE_KEY_PATH and REALTIME_JWT_PUBLIC_KEY_PATH");
        }
        loadKeyPair(new KeyPaths(Path.of(privateKeyPath), Path.of(publicKeyPath)));
    }

    private void loadKeyPair(KeyPaths paths) {
        try {
            KeyFactory factory = KeyFactory.getInstance("RSA");
            privateKey = factory.generatePrivate(new PKCS8EncodedKeySpec(readPem(paths.privateKey(), "PRIVATE KEY")));
            publicKey = (RSAPublicKey) factory.generatePublic(new X509EncodedKeySpec(readPem(paths.publicKey(), "PUBLIC KEY")));
            if (publicKey.getModulus().bitLength() < 2048) {
                throw new IllegalStateException("Realtime JWT RSA key must be at least 2048 bits");
            }
            if (!((RSAPrivateKey) privateKey).getModulus().equals(publicKey.getModulus())) {
                throw new IllegalStateException("Realtime JWT RSA private and public keys do not match");
            }
            if (keyId.isBlank()) {
                throw new IllegalStateException("Realtime JWT key ID must not be blank");
            }
        } catch (Exception e) {
            throw new IllegalStateException("Could not load the configured realtime JWT RSA key pair", e);
        }
    }

    public KeyStatus keyStatus() {
        boolean configured = isConfigured();
        KeyPaths paths = keyPaths();
        boolean generated = Files.isRegularFile(paths.privateKey(), LinkOption.NOFOLLOW_LINKS)
                && Files.isRegularFile(paths.publicKey(), LinkOption.NOFOLLOW_LINKS);
        return new KeyStatus(configured, generated, generated && !configured, keyId);
    }

    public synchronized KeyStatus generateKeyPair() {
        if (isConfigured()) {
            throw new KeyGenerationException(409, "Las claves de Realtime ya están configuradas.");
        }

        KeyPaths paths = keyPaths();
        if (Files.exists(paths.privateKey(), LinkOption.NOFOLLOW_LINKS)
                || Files.exists(paths.publicKey(), LinkOption.NOFOLLOW_LINKS)) {
            throw new KeyGenerationException(
                    409,
                    "Ya existe al menos una clave de Realtime. No se sobrescribirá ningún archivo.");
        }

        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(RSA_KEY_BITS);
            KeyPair keyPair = generator.generateKeyPair();
            Path parent = paths.privateKey().getParent();
            if (parent == null || paths.publicKey().getParent() == null) {
                throw new KeyGenerationException(503, "Las rutas de claves de Realtime deben incluir una carpeta.");
            }
            Files.createDirectories(parent);
            Files.createDirectories(paths.publicKey().getParent());

            Path stagedPrivate = Files.createTempFile(parent, ".jchat-realtime-private-", ".tmp");
            Path stagedPublic = Files.createTempFile(paths.publicKey().getParent(), ".jchat-realtime-public-", ".tmp");
            boolean privateInstalled = false;
            boolean publicInstalled = false;
            try {
                writePrivatePem(stagedPrivate, keyPair.getPrivate().getEncoded());
                writePublicPem(stagedPublic, keyPair.getPublic().getEncoded());
                Files.move(stagedPrivate, paths.privateKey(), StandardCopyOption.ATOMIC_MOVE);
                privateInstalled = true;
                Files.move(stagedPublic, paths.publicKey(), StandardCopyOption.ATOMIC_MOVE);
                publicInstalled = true;
            } catch (Exception exception) {
                if (privateInstalled) Files.deleteIfExists(paths.privateKey());
                if (publicInstalled) Files.deleteIfExists(paths.publicKey());
                throw exception;
            } finally {
                Files.deleteIfExists(stagedPrivate);
                Files.deleteIfExists(stagedPublic);
            }
            return keyStatus();
        } catch (KeyGenerationException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new KeyGenerationException(503, "No se pudieron generar las claves RSA de Realtime.");
        }
    }

    private KeyPaths keyPaths() {
        boolean hasPrivateKeyPath = isConfiguredKeyPath(privateKeyPath);
        boolean hasPublicKeyPath = isConfiguredKeyPath(publicKeyPath);
        if (hasPrivateKeyPath != hasPublicKeyPath) {
            throw new KeyGenerationException(
                    503,
                    "Configura ambas rutas REALTIME_JWT_PRIVATE_KEY_PATH y REALTIME_JWT_PUBLIC_KEY_PATH.");
        }
        if (hasPrivateKeyPath) {
            return new KeyPaths(Path.of(privateKeyPath).toAbsolutePath().normalize(),
                    Path.of(publicKeyPath).toAbsolutePath().normalize());
        }
        return defaultKeyPaths();
    }

    private static KeyPaths defaultKeyPaths() {
        String userHome = System.getProperty("user.home");
        if (userHome == null || userHome.isBlank()) {
            throw new KeyGenerationException(503, "No se pudo determinar la carpeta de claves de Realtime.");
        }
        Path privateKey = Path.of(userHome, ".jchat", "realtime-private.pem");
        Path publicKey = defaultPublicKeyPath();
        return new KeyPaths(privateKey.toAbsolutePath().normalize(), publicKey.toAbsolutePath().normalize());
    }

    private static Path defaultPublicKeyPath() {
        Path workingDirectory = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
        Path directoryName = workingDirectory.getFileName();
        if (directoryName != null && "backend".equalsIgnoreCase(directoryName.toString())) {
            return workingDirectory.resolve("../realtime/keys/realtime-public.pem").normalize();
        }
        if (directoryName != null && "realtime".equalsIgnoreCase(directoryName.toString())) {
            return workingDirectory.resolve("keys/realtime-public.pem").normalize();
        }
        return workingDirectory.resolve("realtime/keys/realtime-public.pem").normalize();
    }

    private static void writePrivatePem(Path path, byte[] encoded) throws Exception {
        Files.writeString(path, pem("PRIVATE KEY", encoded), StandardCharsets.UTF_8,
                StandardOpenOption.TRUNCATE_EXISTING);
        try {
            Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException ignored) {
            // Windows does not expose POSIX permissions.
        }
    }

    private static void writePublicPem(Path path, byte[] encoded) throws Exception {
        Files.writeString(path, pem("PUBLIC KEY", encoded), StandardCharsets.UTF_8,
                StandardOpenOption.TRUNCATE_EXISTING);
    }

    private static String pem(String label, byte[] encoded) {
        return "-----BEGIN " + label + "-----\n"
                + Base64.getMimeEncoder(64, new byte[] {'\n'}).encodeToString(encoded)
                + "\n-----END " + label + "-----\n";
    }

    private static boolean isConfiguredKeyPath(String path) {
        return path != null && !path.isBlank() && !UNCONFIGURED_KEY_PATH.equals(path);
    }

    public IssuedToken issue(
            UUID identityId,
            UUID deviceId,
            Long userId,
            String username,
            String identityRef,
            String deviceName,
            String platform,
            String sessionId,
            List<String> groups) {
        long issuedAt = Instant.now().getEpochSecond();
        long expiresAt = issuedAt + TOKEN_TTL_SECONDS;
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("iss", issuer);
        claims.put("aud", AUDIENCE);
        claims.put("sub", identityId.toString());
        claims.put("device_id", deviceId.toString());
        claims.put("user_id", userId.toString());
        claims.put("username", username);
        claims.put("identity_ref", identityRef);
        claims.put("device_name", deviceName);
        claims.put("platform", platform);
        claims.put("session_id", sessionId);
        claims.put("groups", groups);
        claims.put("permissions", List.of("realtime:connect", "realtime:send"));
        claims.put("typ", "access");
        claims.put("iat", issuedAt);
        claims.put("exp", expiresAt);
        claims.put("jti", UUID.randomUUID().toString());
        return new IssuedToken(signClaims(claims), expiresAt);
    }

    public String signClaims(Map<String, Object> claims) {
        requireConfiguredPrivateKey();
        try {
            Map<String, Object> header = Map.of("alg", "RS256", "typ", "JWT", "kid", keyId);
            String unsigned = encodeJson(header) + "." + encodeJson(claims);
            Signature signature = Signature.getInstance("SHA256withRSA");
            signature.initSign(privateKey);
            signature.update(unsigned.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            return unsigned + "." + Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(signature.sign());
        } catch (Exception e) {
            throw new IllegalStateException("Could not sign RS256 JWT", e);
        }
    }

    public Optional<Map<String, Object>> verifyClaims(String token) {
        return Optional.ofNullable(verifyClaimsDetailed(token).claims());
    }

    public VerificationResult verifyClaimsDetailed(String token) {
        if (token == null || token.isBlank()) {
            return new VerificationResult(null, "token_missing");
        }
        if (publicKey == null) {
            return new VerificationResult(null, "token_invalid");
        }
        try {
            String[] parts = token.split("\\.", -1);
            if (parts.length != 3) {
                return new VerificationResult(null, "token_invalid");
            }
            Map<String, Object> header = objectMapper.readValue(
                    Base64.getUrlDecoder().decode(parts[0]), new TypeReference<>() {});
            if (!"RS256".equals(header.get("alg")) || !"JWT".equals(header.get("typ"))
                    || !keyId.equals(header.get("kid"))) {
                return new VerificationResult(null, "token_invalid");
            }
            Signature verifier = Signature.getInstance("SHA256withRSA");
            verifier.initVerify(publicKey);
            verifier.update((parts[0] + "." + parts[1]).getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            if (!verifier.verify(Base64.getUrlDecoder().decode(parts[2]))) {
                return new VerificationResult(null, "token_invalid");
            }
            Map<String, Object> claims = objectMapper.readValue(
                    Base64.getUrlDecoder().decode(parts[1]), new TypeReference<>() {});
            if (!issuer.equals(claims.get("iss"))) {
                return new VerificationResult(null, "token_issuer_mismatch");
            }
            if (!(claims.get("exp") instanceof Number expiration)) {
                return new VerificationResult(null, "token_invalid");
            }
            if (expiration.longValue() <= Instant.now().getEpochSecond()) {
                return new VerificationResult(null, "token_expired");
            }
            return new VerificationResult(claims, null);
        } catch (Exception e) {
            return new VerificationResult(null, "token_invalid");
        }
    }

    public boolean isConfigured() {
        return privateKey != null && publicKey != null;
    }

    public Map<String, Object> jwks() {
        if (publicKey == null) {
            throw new IllegalStateException("Realtime JWT RSA public key is not configured");
        }
        return Map.of("keys", List.of(Map.of(
                "kty", "RSA",
                "use", "sig",
                "alg", "RS256",
                "kid", keyId,
                "n", encodeUnsigned(publicKey.getModulus().toByteArray()),
                "e", encodeUnsigned(publicKey.getPublicExponent().toByteArray()))));
    }

    public record IssuedToken(String token, long expiresAt) {
    }

    public record VerificationResult(Map<String, Object> claims, String failureReason) {
        public boolean verified() {
            return claims != null;
        }
    }

    private String encodeJson(Object value) throws Exception {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(objectMapper.writeValueAsBytes(value));
    }

    private void requireConfiguredPrivateKey() {
        if (privateKey == null || publicKey == null) {
            throw new IllegalStateException("Realtime JWT RSA keys are not configured");
        }
    }

    private static String encodeUnsigned(byte[] bytes) {
        int start = bytes.length > 1 && bytes[0] == 0 ? 1 : 0;
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(java.util.Arrays.copyOfRange(bytes, start, bytes.length));
    }

    private static byte[] readPem(Path path, String label) throws Exception {
        String pem = Files.readString(path);
        String begin = "-----BEGIN " + label + "-----";
        String end = "-----END " + label + "-----";
        if (!pem.contains(begin) || !pem.contains(end)) {
            throw new IllegalArgumentException("Invalid PEM key file: " + path);
        }
        String encoded = pem.substring(pem.indexOf(begin) + begin.length(), pem.indexOf(end))
                .replaceAll("\\s", "");
        return Base64.getDecoder().decode(encoded);
    }

    private record KeyPaths(Path privateKey, Path publicKey) {
    }
}
