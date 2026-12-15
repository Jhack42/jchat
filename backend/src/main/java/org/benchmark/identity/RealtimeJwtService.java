package org.benchmark.identity;

import jakarta.annotation.PostConstruct;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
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

    @PostConstruct
    void loadKeys() {
        boolean hasPrivateKeyPath = isConfiguredKeyPath(privateKeyPath);
        boolean hasPublicKeyPath = isConfiguredKeyPath(publicKeyPath);
        if (!hasPrivateKeyPath && !hasPublicKeyPath) {
            return;
        }
        if (hasPrivateKeyPath != hasPublicKeyPath) {
            throw new IllegalStateException("Configure both REALTIME_JWT_PRIVATE_KEY_PATH and REALTIME_JWT_PUBLIC_KEY_PATH");
        }
        try {
            KeyFactory factory = KeyFactory.getInstance("RSA");
            privateKey = factory.generatePrivate(new PKCS8EncodedKeySpec(readPem(privateKeyPath, "PRIVATE KEY")));
            publicKey = (RSAPublicKey) factory.generatePublic(new X509EncodedKeySpec(readPem(publicKeyPath, "PUBLIC KEY")));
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

    private static byte[] readPem(String path, String label) throws Exception {
        String pem = Files.readString(Path.of(path));
        String begin = "-----BEGIN " + label + "-----";
        String end = "-----END " + label + "-----";
        if (!pem.contains(begin) || !pem.contains(end)) {
            throw new IllegalArgumentException("Invalid PEM key file: " + path);
        }
        String encoded = pem.substring(pem.indexOf(begin) + begin.length(), pem.indexOf(end))
                .replaceAll("\\s", "");
        return Base64.getDecoder().decode(encoded);
    }
}
