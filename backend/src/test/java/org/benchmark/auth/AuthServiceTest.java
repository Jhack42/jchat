package org.benchmark.auth;

import jakarta.persistence.EntityManager;
import org.benchmark.identity.UserIdentityLink;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuthServiceTest {
    @Test
    void acceptsAnActiveSessionBoundToItsActiveDeviceAndIdentity() {
        UUID identityId = UUID.randomUUID();
        UUID deviceId = UUID.randomUUID();
        UserAccount user = user();
        AuthSession session = session(user.id);
        session.identityId = identityId;
        session.deviceId = deviceId;
        UserIdentityLink link = new UserIdentityLink();
        link.userId = user.id;
        link.identityId = identityId;

        AuthService.AuthenticationResult result = service(
                claims(identityId.toString(), true),
                session,
                user,
                link,
                List.of((Object) new Object[]{identityId, "ACTIVE"}))
                .authenticateSession("test-token");

        assertTrue(result.authenticated());
        assertSame(user, result.user());
        assertSame(session, result.session());
    }

    @Test
    void distinguishesRevokedSessionsAndAccountMismatches() {
        UserAccount user = user();
        AuthService.AuthenticationResult missing = service(
                claims("42", false), null, user, null, List.of())
                .authenticateSession("test-token");
        assertEquals("session_missing", missing.failureReason());

        AuthSession revoked = session(user.id);
        revoked.revoked = true;

        AuthService.AuthenticationResult revokedResult = service(
                claims("42", false), revoked, user, null, List.of())
                .authenticateSession("test-token");
        assertEquals("session_revoked", revokedResult.failureReason());

        AuthSession wrongAccount = session(99L);
        AuthService.AuthenticationResult mismatchResult = service(
                claims("42", false), wrongAccount, user, null, List.of())
                .authenticateSession("test-token");
        assertEquals("session_account_mismatch", mismatchResult.failureReason());
    }

    @Test
    void distinguishesRevokedDevicesFromSessionDeviceMismatches() {
        UUID identityId = UUID.randomUUID();
        UUID deviceId = UUID.randomUUID();
        UserAccount user = user();
        AuthSession session = session(user.id);
        session.identityId = identityId;
        session.deviceId = deviceId;
        UserIdentityLink link = new UserIdentityLink();
        link.userId = user.id;
        link.identityId = identityId;

        AuthService.AuthenticationResult revokedDevice = service(
                claims(identityId.toString(), true),
                session,
                user,
                link,
                List.of((Object) new Object[]{identityId, "REVOKED"}))
                .authenticateSession("test-token");
        assertEquals("device_revoked", revokedDevice.failureReason());

        AuthService.AuthenticationResult wrongDeviceIdentity = service(
                claims(identityId.toString(), true),
                session,
                user,
                link,
                List.of((Object) new Object[]{UUID.randomUUID(), "ACTIVE"}))
                .authenticateSession("test-token");
        assertEquals("session_device_mismatch", wrongDeviceIdentity.failureReason());
    }

    @Test
    void bindingRotatesTheSessionAndTheReturnedTokenAuthenticatesTheNewDevice() {
        UUID identityId = UUID.randomUUID();
        UUID deviceId = UUID.randomUUID();
        UserAccount user = user();
        AuthSession oldSession = session(user.id);
        oldSession.deviceType = "MOBILE";
        UserIdentityLink link = new UserIdentityLink();
        link.userId = user.id;
        link.identityId = identityId;

        Map<String, Object> oldClaims = Map.of("jti", oldSession.id);
        Map<String, Object> rotatedClaims = new HashMap<>();
        Map<String, AuthSession> sessions = new HashMap<>();
        sessions.put(oldSession.id, oldSession);
        AuthService auth = new AuthService() {
            @Override
            public List<String> rolesFor(long userId) {
                return List.of("ROLE_USER");
            }
        };
        auth.tokenService = new AuthTokenService() {
            @Override
            public Optional<Map<String, Object>> verify(String token) {
                return Optional.of("rotated-token".equals(token) ? rotatedClaims : oldClaims);
            }

            @Override
            public VerificationResult verifyDetailed(String token) {
                return new VerificationResult(
                        "rotated-token".equals(token) ? rotatedClaims : oldClaims,
                        null);
            }

            @Override
            public String sign(Map<String, Object> claims) {
                rotatedClaims.putAll(claims);
                return "rotated-token";
            }
        };
        auth.entityManager = rotationEntityManager(
                sessions,
                user,
                link,
                List.of((Object) new Object[]{identityId, "ACTIVE"}));

        String rotatedToken = auth.bindCurrentSessionToDevice(
                "old-token", user, identityId, deviceId);

        assertEquals("rotated-token", rotatedToken);
        assertTrue(oldSession.revoked);
        AuthSession replacement = sessions.get((String) rotatedClaims.get("jti"));
        assertEquals(deviceId, replacement.deviceId);
        assertEquals(identityId, replacement.identityId);
        assertTrue(auth.authenticateSession(rotatedToken).authenticated());
    }

    private static AuthService service(
            Map<String, Object> claims,
            AuthSession session,
            UserAccount user,
            UserIdentityLink link,
            List<?> deviceRows
    ) {
        AuthService auth = new AuthService();
        auth.tokenService = new AuthTokenService() {
            @Override
            public VerificationResult verifyDetailed(String token) {
                return new VerificationResult(claims, null);
            }
        };
        auth.entityManager = entityManager(session, user, link, deviceRows);
        return auth;
    }

    private static EntityManager entityManager(
            AuthSession session,
            UserAccount user,
            UserIdentityLink link,
            List<?> deviceRows
    ) {
        return (EntityManager) Proxy.newProxyInstance(
                EntityManager.class.getClassLoader(),
                new Class<?>[]{EntityManager.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "find" -> {
                        Class<?> entityType = (Class<?>) args[0];
                        if (entityType == AuthSession.class) yield session;
                        if (entityType == UserAccount.class) yield user;
                        if (entityType == UserIdentityLink.class) yield link;
                        yield null;
                    }
                    case "createNativeQuery" -> nativeQuery(deviceRows, method.getReturnType());
                    case "toString" -> "test-entity-manager";
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private static Object nativeQuery(List<?> resultRows, Class<?> queryType) {
        Object[] self = new Object[1];
        self[0] = Proxy.newProxyInstance(
                queryType.getClassLoader(),
                new Class<?>[]{queryType},
                (proxy, method, args) -> switch (method.getName()) {
                    case "setParameter" -> self[0];
                    case "getResultList" -> resultRows;
                    case "toString" -> "test-native-query";
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        return self[0];
    }

    private static EntityManager rotationEntityManager(
            Map<String, AuthSession> sessions,
            UserAccount user,
            UserIdentityLink link,
            List<?> deviceRows
    ) {
        AtomicInteger nativeQueryCount = new AtomicInteger();
        Object[] activeDevice = (Object[]) deviceRows.get(0);
        return (EntityManager) Proxy.newProxyInstance(
                EntityManager.class.getClassLoader(),
                new Class<?>[]{EntityManager.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "find" -> {
                        Class<?> entityType = (Class<?>) args[0];
                        if (entityType == AuthSession.class) yield sessions.get(args[1]);
                        if (entityType == UserAccount.class) yield user;
                        if (entityType == UserIdentityLink.class) yield link;
                        yield null;
                    }
                    case "createNativeQuery" -> {
                        List<?> rows = nativeQueryCount.getAndIncrement() == 0
                                ? List.of(activeDevice[0])
                                : deviceRows;
                        yield nativeQuery(rows, method.getReturnType());
                    }
                    case "createQuery" -> updateQuery(method.getReturnType());
                    case "persist" -> {
                        AuthSession saved = (AuthSession) args[0];
                        sessions.put(saved.id, saved);
                        yield null;
                    }
                    case "merge" -> args[0];
                    case "toString" -> "test-entity-manager";
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private static Object updateQuery(Class<?> queryType) {
        Object[] self = new Object[1];
        self[0] = Proxy.newProxyInstance(
                queryType.getClassLoader(),
                new Class<?>[]{queryType},
                (proxy, method, args) -> switch (method.getName()) {
                    case "setParameter", "setMaxResults" -> self[0];
                    case "executeUpdate" -> 0;
                    case "getResultList" -> new ArrayList<>();
                    case "getResultStream" -> Stream.empty();
                    case "getSingleResult" -> 0L;
                    case "toString" -> "test-update-query";
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        return self[0];
    }

    private static UserAccount user() {
        UserAccount user = new UserAccount();
        user.id = 42L;
        user.enabled = true;
        user.blocked = false;
        return user;
    }

    private static AuthSession session(Long userId) {
        AuthSession session = new AuthSession();
        session.id = "session-1";
        session.userId = userId;
        session.expiresAt = LocalDateTime.now().plusMinutes(10);
        session.revoked = false;
        return session;
    }

    private static Map<String, Object> claims(String subject, boolean identityBound) {
        return Map.of(
                "typ", "access",
                "sub", subject,
                "jti", "session-1",
                "account_id", "42",
                "aud", identityBound ? "jchat-api" : "jchat-migration");
    }
}
