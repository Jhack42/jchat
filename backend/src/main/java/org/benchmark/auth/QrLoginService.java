package org.benchmark.auth;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.transaction.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;

@ApplicationScoped
public class QrLoginService {
    private static final long CHALLENGE_TTL_SECONDS = 120;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

    @Inject
    EntityManager entityManager;

    @Inject
    AuthService auth;

    @Inject
    QrLoginConfigurationService qrLoginConfiguration;

    public record StartedChallenge(String challengeId, String secret, String browserSecret,
                                   long expiresAt) {
    }

    @Transactional
    public StartedChallenge start(String requestingDeviceName) {
        requireQrLoginEnabled();
        UUID id = UUID.randomUUID();
        String qrSecret = randomSecret();
        String browserSecret = randomSecret();
        LocalDateTime now = LocalDateTime.now();
        entityManager.createQuery(
                        "DELETE FROM QrLoginChallenge c WHERE c.expiresAt < :cutoff "
                                + "OR (c.status = 'CONSUMED' AND c.consumedAt < :cutoff)")
                .setParameter("cutoff", now.minusDays(1))
                .executeUpdate();
        QrLoginChallenge challenge = QrLoginChallenge.create(id);
        challenge.qrSecretHash = hashSecret(qrSecret);
        challenge.browserSecretHash = hashSecret(browserSecret);
        challenge.createdAt = now;
        challenge.expiresAt = now.plusSeconds(CHALLENGE_TTL_SECONDS);
        challenge.status = "PENDING";
        challenge.deviceName = boundedDeviceName(requestingDeviceName);
        entityManager.persist(challenge);
        return new StartedChallenge(id.toString(), qrSecret, browserSecret,
                challenge.expiresAt.toEpochSecond(java.time.ZoneOffset.UTC));
    }

    @Transactional
    public Map<String, Object> status(String challengeId, String browserSecret) {
        requireQrLoginEnabled();
        QrLoginChallenge challenge = findForBrowser(challengeId, browserSecret);
        expireIfNeeded(challenge);
        return Map.of(
                "success", true,
                "status", challenge.status,
                "expiresAt", challenge.expiresAt.toEpochSecond(java.time.ZoneOffset.UTC));
    }

    @Transactional
    public String exchange(String challengeId, String browserSecret) {
        requireQrLoginEnabled();
        QrLoginChallenge challenge = findForBrowser(challengeId, browserSecret);
        expireIfNeeded(challenge);
        require("APPROVED".equals(challenge.status) && challenge.approvedUserId != null,
                409, "El inicio de sesión todavía no ha sido aprobado");
        UserAccount user = entityManager.find(UserAccount.class, challenge.approvedUserId);
        require(user != null && user.enabled && !user.blocked && user.emailVerified,
                403, "La cuenta ya no puede iniciar sesión");
        challenge.status = "CONSUMED";
        challenge.consumedAt = LocalDateTime.now();
        entityManager.merge(challenge);
        return auth.createQrWebSession(user, challenge.deviceName);
    }

    @Transactional
    public Map<String, Object> approve(String mobileToken, String challengeId, String secret) {
        requireQrLoginEnabled();
        require(auth.isMobileSession(mobileToken), 403,
                "Aprueba el inicio únicamente desde una sesión de la app móvil");
        UserAccount user = auth.currentUser(mobileToken)
                .orElseThrow(() -> error(401, "Autenticación requerida"));
        require(user.emailVerified, 403, "Verifica el correo antes de vincular dispositivos");
        QrLoginChallenge challenge = find(challengeId);
        verifySecret(challenge.qrSecretHash, secret);
        expireIfNeeded(challenge);
        require("PENDING".equals(challenge.status), 409,
                "Este código ya fue aprobado, consumido o expiró");
        challenge.status = "APPROVED";
        challenge.approvedUserId = user.id;
        challenge.approvedAt = LocalDateTime.now();
        entityManager.merge(challenge);
        return Map.of("success", true, "message", "Inicio de sesión web aprobado");
    }

    @Transactional
    public Map<String, Object> details(String mobileToken, String challengeId, String secret) {
        requireQrLoginEnabled();
        require(auth.isMobileSession(mobileToken), 403,
                "Consulta el código únicamente desde una sesión de la app móvil");
        UserAccount user = auth.currentUser(mobileToken)
                .orElseThrow(() -> error(401, "Autenticación requerida"));
        require(user.emailVerified, 403, "Verifica el correo antes de vincular dispositivos");
        QrLoginChallenge challenge = find(challengeId);
        verifySecret(challenge.qrSecretHash, secret);
        expireIfNeeded(challenge);
        require("PENDING".equals(challenge.status), 409,
                "Este código ya fue aprobado, consumido o expiró");
        return Map.of(
                "success", true,
                "deviceName", challenge.deviceName == null ? "Navegador web" : challenge.deviceName,
                "expiresAt", challenge.expiresAt.toEpochSecond(java.time.ZoneOffset.UTC));
    }

    public boolean isEnabled() {
        return qrLoginConfiguration.isEnabled() && !auth.isInitialRegistrationOpen();
    }

    private void requireQrLoginEnabled() {
        if (!isEnabled()) {
            throw error(404, "El inicio de sesión por QR todavía no está habilitado");
        }
    }

    private QrLoginChallenge findForBrowser(String challengeId, String browserSecret) {
        QrLoginChallenge challenge = find(challengeId);
        verifySecret(challenge.browserSecretHash, browserSecret);
        return challenge;
    }

    private QrLoginChallenge find(String challengeId) {
        UUID id;
        try {
            id = UUID.fromString(challengeId);
        } catch (IllegalArgumentException | NullPointerException exception) {
            throw error(404, "Desafío de inicio no encontrado");
        }
        QrLoginChallenge challenge = entityManager.find(
                QrLoginChallenge.class, id.toString(), LockModeType.PESSIMISTIC_WRITE);
        if (challenge == null) {
            throw error(404, "Desafío de inicio no encontrado");
        }
        return challenge;
    }

    private static void verifySecret(byte[] expectedHash, String encodedSecret) {
        if (encodedSecret == null || encodedSecret.isBlank()) {
            throw error(401, "Secreto de desafío requerido");
        }
        try {
            byte[] secret = DECODER.decode(encodedSecret);
            require(secret.length == 32
                            && MessageDigest.isEqual(expectedHash, hashSecret(encodedSecret)),
                    401, "Desafío de inicio inválido");
        } catch (IllegalArgumentException exception) {
            throw error(401, "Desafío de inicio inválido");
        }
    }

    private void expireIfNeeded(QrLoginChallenge challenge) {
        if (("PENDING".equals(challenge.status) || "APPROVED".equals(challenge.status))
                && !challenge.expiresAt.isAfter(LocalDateTime.now())) {
            challenge.status = "EXPIRED";
            entityManager.merge(challenge);
        }
    }

    private static String randomSecret() {
        byte[] secret = new byte[32];
        RANDOM.nextBytes(secret);
        return ENCODER.encodeToString(secret);
    }

    private static String boundedDeviceName(String value) {
        if (value == null || value.isBlank()) {
            return "Navegador web";
        }
        String normalized = value.replaceAll("[\\p{Cntrl}]", " ").trim();
        return normalized.isEmpty() ? "Navegador web"
                : normalized.substring(0, Math.min(normalized.length(), 120));
    }

    private static byte[] hashSecret(String secret) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(secret.getBytes(StandardCharsets.US_ASCII));
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private static void require(boolean condition, int status, String message) {
        if (!condition) {
            throw error(status, message);
        }
    }

    private static jakarta.ws.rs.WebApplicationException error(int status, String message) {
        return new jakarta.ws.rs.WebApplicationException(jakarta.ws.rs.core.Response.status(status)
                .entity(Map.of("success", false, "message", message))
                .type(jakarta.ws.rs.core.MediaType.APPLICATION_JSON)
                .build());
    }
}
