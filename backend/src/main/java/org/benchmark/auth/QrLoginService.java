package org.benchmark.auth;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.transaction.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import org.jboss.logging.Logger;

@ApplicationScoped
public class QrLoginService {
    private static final Logger LOG = Logger.getLogger(QrLoginService.class);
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
        return start(requestingDeviceName, null);
    }

    @Transactional
    public StartedChallenge start(String requestingDeviceName, String browserGenerationId) {
        requireQrLoginEnabled();
        UUID id = UUID.randomUUID();
        String qrSecret = randomSecret();
        String browserSecret = randomSecret();
        Instant now = Instant.now();
        if (browserGenerationId != null && !browserGenerationId.isBlank()) {
            entityManager.createQuery(
                            "UPDATE QrLoginChallenge c SET c.status = 'EXPIRED' "
                                    + "WHERE c.browserGenerationId = :generationId "
                                    + "AND c.status = 'PENDING'")
                    .setParameter("generationId", browserGenerationId)
                    .executeUpdate();
        }
        entityManager.createQuery(
                        "DELETE FROM QrLoginChallenge c WHERE c.expiresAt < :cutoff "
                                + "OR (c.status = 'CONSUMED' AND c.consumedAt < :cutoff)")
                .setParameter("cutoff", now.minusSeconds(86400))
                .executeUpdate();
        QrLoginChallenge challenge = QrLoginChallenge.create(id);
        challenge.qrSecretHash = hashSecret(qrSecret);
        challenge.browserSecretHash = hashSecret(browserSecret);
        challenge.createdAt = now;
        challenge.expiresAt = now.plusSeconds(CHALLENGE_TTL_SECONDS);
        challenge.status = "PENDING";
        challenge.deviceName = boundedDeviceName(requestingDeviceName);
        challenge.browserGenerationId = normalizedGenerationId(browserGenerationId);
        entityManager.persist(challenge);
        return new StartedChallenge(id.toString(), qrSecret, browserSecret,
                challenge.expiresAt.getEpochSecond());
    }

    @Transactional
    public Map<String, Object> status(String challengeId, String browserSecret) {
        requireQrLoginEnabled();
        QrLoginChallenge challenge = findForBrowser(challengeId, browserSecret);
        expireIfNeeded(challenge);
        LOG.infof("QR status challenge=%s status=%s",
                shortChallengeId(challengeId), challenge.status);
        return Map.of(
                "success", true,
                "status", challenge.status,
                "expiresAt", challenge.expiresAt.getEpochSecond());
    }

    @Transactional
    public String exchange(String challengeId, String browserSecret) {
        requireQrLoginEnabled();
        QrLoginChallenge challenge = findForBrowser(challengeId, browserSecret);
        expireIfNeeded(challenge);
        LOG.infof("QR exchange challenge=%s status=%s",
                shortChallengeId(challengeId), challenge.status);
        if ("CONSUMED".equals(challenge.status)) {
            require(challenge.exchangeSessionId != null,
                    409, "La sesión QR ya fue consumida");
            String existingToken = auth.reissueSessionToken(challenge.exchangeSessionId);
            require(existingToken != null, 409,
                    "La sesión creada por este QR ya no está disponible");
            return existingToken;
        }
        require("APPROVED".equals(challenge.status) && challenge.approvedUserId != null,
                409, "El inicio de sesión todavía no ha sido aprobado");
        UserAccount user = entityManager.find(UserAccount.class, challenge.approvedUserId);
        require(user != null && user.enabled && !user.blocked && user.emailVerified,
                403, "La cuenta ya no puede iniciar sesión");
        String token = auth.createQrWebSession(user, challenge.deviceName);
        String sessionId = auth.sessionIdFromToken(token);
        require(sessionId != null, 500, "No se pudo identificar la sesión web creada");
        challenge.status = "CONSUMED";
        challenge.consumedAt = Instant.now();
        challenge.exchangeSessionId = sessionId;
        entityManager.merge(challenge);
        return token;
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
        String mobileSessionId = auth.sessionIdFromToken(mobileToken);
        require(mobileSessionId != null, 401, "Sesión móvil no válida");
        challenge.status = "APPROVED";
        challenge.approvedUserId = user.id;
        challenge.approvedAt = Instant.now();
        challenge.approvedMobileSessionId = mobileSessionId;
        entityManager.merge(challenge);
        LOG.infof("QR approved challenge=%s", shortChallengeId(challengeId));
        return Map.of("success", true, "message", "Inicio de sesión web aprobado");
    }

    @Transactional
    public Map<String, Object> reject(String mobileToken, String challengeId, String secret) {
        requireQrLoginEnabled();
        require(auth.isMobileSession(mobileToken), 403,
                "Rechaza el inicio únicamente desde una sesión de la app móvil");
        UserAccount user = auth.currentUser(mobileToken)
                .orElseThrow(() -> error(401, "Autenticación requerida"));
        require(user.emailVerified, 403, "Verifica el correo antes de vincular dispositivos");
        QrLoginChallenge challenge = find(challengeId);
        verifySecret(challenge.qrSecretHash, secret);
        expireIfNeeded(challenge);
        require("PENDING".equals(challenge.status), 409,
                "Este código ya fue aprobado, rechazado, consumido o expiró");
        String mobileSessionId = auth.sessionIdFromToken(mobileToken);
        require(mobileSessionId != null, 401, "Sesión móvil no válida");
        challenge.status = "REJECTED";
        challenge.rejectedUserId = user.id;
        challenge.rejectedAt = Instant.now();
        challenge.rejectedMobileSessionId = mobileSessionId;
        entityManager.merge(challenge);
        LOG.infof("QR rejected challenge=%s", shortChallengeId(challengeId));
        return Map.of("success", true, "message", "Inicio de sesión web rechazado");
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
                "expiresAt", challenge.expiresAt.getEpochSecond());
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
                && !challenge.expiresAt.isAfter(Instant.now())) {
            challenge.status = "EXPIRED";
            entityManager.merge(challenge);
        }
    }

    private static String normalizedGenerationId(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return UUID.fromString(value.trim()).toString();
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    private static String shortChallengeId(String challengeId) {
        if (challengeId == null || challengeId.isBlank()) {
            return "desconocido";
        }
        return challengeId.substring(0, Math.min(8, challengeId.length()));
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
