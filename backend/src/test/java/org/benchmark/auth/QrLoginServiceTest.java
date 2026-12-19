package org.benchmark.auth;

import jakarta.ws.rs.WebApplicationException;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class QrLoginServiceTest {
    @Test
    void doesNotStartQrLoginUntilEnabled() {
        QrLoginService service = new QrLoginService();
        service.qrLoginConfiguration = new QrLoginConfigurationService() {
            @Override
            public boolean isEnabled() {
                return false;
            }
        };

        WebApplicationException exception =
                assertThrows(WebApplicationException.class, () -> service.start("Browser"));

        assertEquals(404, exception.getResponse().getStatus());
    }

    @Test
    void consumedChallengeDoesNotCreateAnotherSessionOnRetry() {
        String browserSecret = randomEncodedSecret();
        String qrSecret = randomEncodedSecret();
        QrLoginChallenge challenge = challenge(browserSecret, qrSecret);
        challenge.status = "APPROVED";
        challenge.approvedUserId = 42L;

        UserAccount user = new UserAccount();
        user.id = 42L;
        user.enabled = true;
        user.blocked = false;
        user.emailVerified = true;

        AuthService auth = new AuthService() {
            @Override
            public String createQrWebSession(UserAccount account, String deviceName) {
                return "qr-web-token";
            }

            @Override
            public String sessionIdFromToken(String token) {
                return "qr-web-session";
            }

            @Override
            public String reissueSessionToken(String sessionId) {
                return "qr-web-token-reissued";
            }

            @Override
            public boolean isInitialRegistrationOpen() {
                return false;
            }
        };

        QrLoginService service = service(challenge, user, auth);
        String first = service.exchange(challenge.id, browserSecret);
        String retry = service.exchange(challenge.id, browserSecret);

        assertEquals("qr-web-token", first);
        assertEquals("qr-web-token-reissued", retry);
        assertEquals("CONSUMED", challenge.status);
        assertEquals("qr-web-session", challenge.exchangeSessionId);
    }

    @Test
    void rejectChangesPendingChallengeToRejected() {
        String browserSecret = randomEncodedSecret();
        String qrSecret = randomEncodedSecret();
        QrLoginChallenge challenge = challenge(browserSecret, qrSecret);
        challenge.status = "PENDING";

        UserAccount user = new UserAccount();
        user.id = 42L;
        user.enabled = true;
        user.blocked = false;
        user.emailVerified = true;

        AuthService auth = new AuthService() {
            @Override
            public boolean isMobileSession(String token) {
                return true;
            }

            @Override
            public Optional<UserAccount> currentUser(String token) {
                return Optional.of(user);
            }

            @Override
            public String sessionIdFromToken(String token) {
                return "mobile-session";
            }

            @Override
            public boolean isInitialRegistrationOpen() {
                return false;
            }
        };

        QrLoginService service = service(challenge, user, auth);
        java.util.Map<String, Object> result = service.reject("mobile-token", challenge.id, qrSecret);

        assertEquals("REJECTED", challenge.status);
        assertEquals(42L, challenge.rejectedUserId);
        assertEquals("mobile-session", challenge.rejectedMobileSessionId);
        assertEquals(true, result.get("success"));
    }

    private static QrLoginService service(QrLoginChallenge challenge, UserAccount user, AuthService auth) {
        QrLoginService service = new QrLoginService();
        service.auth = auth;
        service.qrLoginConfiguration = new QrLoginConfigurationService() {
            @Override
            public boolean isEnabled() {
                return true;
            }
        };
        service.entityManager = (EntityManager) Proxy.newProxyInstance(
                EntityManager.class.getClassLoader(),
                new Class<?>[]{EntityManager.class},
                (proxy, method, args) -> {
                    if ("find".equals(method.getName()) && args != null) {
                        Object first = args[0];
                        if (first == QrLoginChallenge.class) return challenge;
                        if (first == UserAccount.class) return user;
                    }
                    if ("merge".equals(method.getName())) return args[0];
                    if ("flush".equals(method.getName())) return null;
                    if ("createQuery".equals(method.getName())) {
                        throw new UnsupportedOperationException("Not used in this unit test");
                    }
                    return null;
                });
        return service;
    }

    private static QrLoginChallenge challenge(String browserSecret, String qrSecret) {
        QrLoginChallenge challenge = QrLoginChallenge.create(UUID.randomUUID());
        challenge.browserSecretHash = hash(browserSecret);
        challenge.qrSecretHash = hash(qrSecret);
        challenge.createdAt = Instant.now();
        challenge.expiresAt = Instant.now().plusSeconds(120);
        challenge.status = "PENDING";
        challenge.browserGenerationId = UUID.randomUUID().toString();
        return challenge;
    }

    private static byte[] hash(String secret) {
        try {
            return MessageDigest.getInstance("SHA-256")
                    .digest(secret.getBytes(StandardCharsets.US_ASCII));
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static String randomEncodedSecret() {
        byte[] secret = new byte[32];
        new java.security.SecureRandom().nextBytes(secret);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
    }
}
