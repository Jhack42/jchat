package org.benchmark.identity;

import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import jakarta.ws.rs.core.HttpHeaders;
import org.benchmark.auth.AuthService;
import org.benchmark.auth.AuthSession;
import org.benchmark.auth.UserAccount;
import org.benchmark.controller.login.AuthControllerSupport;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IdentityResourceTest {
    @Test
    void realtimeAuthorizationRequiresAdminBearerAndRejectsMissingRequest() {
        IdentityResource resource = new IdentityResource();
        resource.realtimeAdminToken = Optional.of("a".repeat(32));
        HttpHeaders headers = (HttpHeaders) Proxy.newProxyInstance(
                HttpHeaders.class.getClassLoader(),
                new Class<?>[]{HttpHeaders.class},
                (proxy, method, args) -> {
                    if ("getHeaderString".equals(method.getName())) return null;
                    if ("hashCode".equals(method.getName())) return System.identityHashCode(proxy);
                    if ("equals".equals(method.getName())) return proxy == args[0];
                    if ("toString".equals(method.getName())) return "HttpHeaders";
                    return null;
                });

        assertEquals(403, resource.realtimeAuthorization(headers, null).getStatus());
    }

    @Test
    void bootstrapChallengePersistsPendingDeviceBeforeChallengeForItsForeignKey() throws Exception {
        UserAccount user = new UserAccount();
        user.id = 1L;
        user.email = "alice@example.com";
        user.emailVerified = true;
        AuthSession session = new AuthSession();
        session.id = "test-session";
        session.userId = user.id;
        List<Object> persisted = new ArrayList<>();
        List<String> operations = new ArrayList<>();
        UUID serverId = UUID.randomUUID();

        IdentityResource resource = new IdentityResource() {
            @Override
            UUID localServerId() {
                return serverId;
            }
        };
        resource.auth = new AuthService() {
            @Override
            public AuthenticationResult authenticateSession(String token) {
                return new AuthenticationResult(user, session, null);
            }
        };
        resource.authControllerSupport = new AuthControllerSupport() {
            @Override
            public String tokenFrom(HttpHeaders headers) {
                return "test-session";
            }
        };
        resource.entityManager = entityManager(user, persisted, operations);

        byte[] identityPublicKey = new byte[32];
        identityPublicKey[0] = 1;
        byte[] devicePublicKey = new byte[32];
        devicePublicKey[0] = 2;
        IdentityResource.BootstrapChallenge challenge = resource.bootstrapChallenge(
                null,
                new IdentityResource.BootstrapChallengeRequest(
                        IdentityCrypto.encode(identityPublicKey),
                        IdentityCrypto.encode(devicePublicKey)));

        Identity pendingIdentity = persisted.stream()
                .filter(Identity.class::isInstance)
                .map(Identity.class::cast)
                .findFirst()
                .orElseThrow();
        IdentityDevice pendingDevice = persisted.stream()
                .filter(IdentityDevice.class::isInstance)
                .map(IdentityDevice.class::cast)
                .findFirst()
                .orElseThrow();
        IdentityEnrollmentChallenge savedChallenge = persisted.stream()
                .filter(IdentityEnrollmentChallenge.class::isInstance)
                .map(IdentityEnrollmentChallenge.class::cast)
                .findFirst()
                .orElseThrow();

        assertEquals("PENDING", pendingIdentity.status);
        assertEquals("PENDING", pendingDevice.status);
        assertEquals(pendingIdentity.id, pendingDevice.identityId);
        assertEquals(challenge.deviceId(), pendingDevice.id);
        assertEquals(challenge.deviceId(), savedChallenge.deviceId);
        assertEquals(pendingDevice.id, savedChallenge.deviceId);
        assertTrue(java.security.MessageDigest.isEqual(devicePublicKey, pendingDevice.signingPublicKey));
        int devicePersisted = operations.indexOf("persist:IdentityDevice");
        int deviceFlushed = operations.subList(devicePersisted + 1, operations.size()).indexOf("flush")
                + devicePersisted + 1;
        int challengePersisted = operations.indexOf("persist:IdentityEnrollmentChallenge");
        assertTrue(devicePersisted < deviceFlushed && deviceFlushed < challengePersisted);
    }

    @Test
    void webDeviceChallengeFlushesDeviceBeforePersistingItsForeignKey() throws Exception {
        UserAccount user = new UserAccount();
        user.id = 1L;
        AuthSession session = new AuthSession();
        session.id = "test-session";
        session.userId = user.id;
        session.deviceType = "WEB";
        UUID identityId = UUID.randomUUID();
        UUID serverId = UUID.randomUUID();
        Identity identity = new Identity();
        identity.id = identityId;
        identity.status = "ACTIVE";
        UserIdentityLink link = new UserIdentityLink();
        link.userId = user.id;
        link.identityId = identityId;
        List<Object> persisted = new ArrayList<>();
        List<String> operations = new ArrayList<>();

        IdentityResource resource = new IdentityResource() {
            @Override
            UUID localServerId() {
                return serverId;
            }
        };
        resource.auth = new AuthService() {
            @Override
            public AuthenticationResult authenticateSession(String token) {
                return new AuthenticationResult(user, session, null);
            }
        };
        resource.authControllerSupport = new AuthControllerSupport() {
            @Override
            public String tokenFrom(HttpHeaders headers) {
                return "test-session";
            }
        };
        resource.entityManager = (EntityManager) Proxy.newProxyInstance(
                EntityManager.class.getClassLoader(),
                new Class<?>[]{EntityManager.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "find" -> {
                        if (args[0] == UserIdentityLink.class) yield link;
                        if (args[0] == Identity.class) yield identity;
                        yield null;
                    }
                    case "createQuery" -> typedQuery();
                    case "persist" -> {
                        persisted.add(args[0]);
                        operations.add("persist:" + args[0].getClass().getSimpleName());
                        yield null;
                    }
                    case "flush" -> {
                        operations.add("flush");
                        yield null;
                    }
                    case "toString" -> "test-entity-manager";
                    default -> throw new UnsupportedOperationException(method.getName());
                });

        byte[] signingPublicKey = new byte[32];
        signingPublicKey[0] = 1;
        resource.requestWebDevice(
                null,
                new IdentityResource.WebDeviceRegistrationRequest(
                        IdentityCrypto.encode(signingPublicKey),
                        "Navegador web"));

        int devicePersisted = operations.indexOf("persist:IdentityDevice");
        int deviceFlushed = operations.indexOf("flush");
        int challengePersisted = operations.indexOf("persist:IdentityOperationChallenge");
        assertTrue(devicePersisted >= 0);
        assertTrue(devicePersisted < deviceFlushed && deviceFlushed < challengePersisted);
        assertTrue(persisted.stream().anyMatch(IdentityOperationChallenge.class::isInstance));
    }

    @Test
    void webDeviceRegistrationCreatesAProofChallengeForAnActiveKey() throws Exception {
        UserAccount user = new UserAccount();
        user.id = 1L;
        AuthSession session = new AuthSession();
        session.id = "new-web-session";
        session.userId = user.id;
        session.deviceType = "WEB";
        UUID identityId = UUID.randomUUID();
        Identity identity = new Identity();
        identity.id = identityId;
        identity.status = "ACTIVE";
        UserIdentityLink link = new UserIdentityLink();
        link.userId = user.id;
        link.identityId = identityId;
        byte[] signingPublicKey = new byte[32];
        signingPublicKey[0] = 9;
        IdentityDevice device = new IdentityDevice();
        device.id = UUID.randomUUID();
        device.identityId = identityId;
        device.signingPublicKey = signingPublicKey;
        device.name = "Navegador web";
        device.type = "WEB";
        device.status = "ACTIVE";
        List<Object> persisted = new ArrayList<>();

        IdentityResource resource = new IdentityResource() {
            @Override
            UUID localServerId() {
                return UUID.randomUUID();
            }
        };
        resource.auth = new AuthService() {
            @Override
            public AuthenticationResult authenticateSession(String token) {
                return new AuthenticationResult(user, session, null);
            }
        };
        resource.authControllerSupport = new AuthControllerSupport() {
            @Override
            public String tokenFrom(HttpHeaders headers) {
                return "new-web-session";
            }
        };
        resource.entityManager = (EntityManager) Proxy.newProxyInstance(
                EntityManager.class.getClassLoader(),
                new Class<?>[]{EntityManager.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "find" -> args[0] == UserIdentityLink.class ? link
                            : args[0] == Identity.class ? identity : null;
                    case "createQuery" -> activeDeviceQuery(device);
                    case "persist" -> {
                        persisted.add(args[0]);
                        yield null;
                    }
                    case "toString" -> "test-entity-manager";
                    default -> throw new UnsupportedOperationException(method.getName());
                });

        java.util.Map<String, Object> response = resource.requestWebDevice(
                null,
                new IdentityResource.WebDeviceRegistrationRequest(
                        IdentityCrypto.encode(signingPublicKey),
                        "Navegador web"));

        assertEquals(false, response.get("registered"));
        assertEquals(device.id, response.get("deviceId"));
        assertTrue(response.get("challengeId") instanceof UUID);
        assertTrue(persisted.stream().anyMatch(IdentityOperationChallenge.class::isInstance));
        assertNull(session.identityId);
        assertNull(session.deviceId);
    }

    private static EntityManager entityManager(
            UserAccount user,
            List<Object> persisted,
            List<String> operations
    ) {
        return (EntityManager) Proxy.newProxyInstance(
                EntityManager.class.getClassLoader(),
                new Class<?>[]{EntityManager.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "find" -> args[0] == UserAccount.class ? user : null;
                    case "createQuery" -> typedQuery();
                    case "persist" -> {
                        persisted.add(args[0]);
                        operations.add("persist:" + args[0].getClass().getSimpleName());
                        yield null;
                    }
                    case "flush" -> {
                        operations.add("flush");
                        yield null;
                    }
                    case "toString" -> "test-entity-manager";
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    @SuppressWarnings("unchecked")
    private static TypedQuery<Object> typedQuery() {
        Object[] self = new Object[1];
        self[0] = Proxy.newProxyInstance(
                TypedQuery.class.getClassLoader(),
                new Class<?>[]{TypedQuery.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "setParameter", "setLockMode" -> self[0];
                    case "getResultList" -> List.of();
                    case "getSingleResult" -> 0L;
                    case "toString" -> "test-typed-query";
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        return (TypedQuery<Object>) self[0];
    }

    @SuppressWarnings("unchecked")
    private static TypedQuery<IdentityDevice> activeDeviceQuery(IdentityDevice device) {
        Object[] self = new Object[1];
        self[0] = Proxy.newProxyInstance(
                TypedQuery.class.getClassLoader(),
                new Class<?>[]{TypedQuery.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "setParameter", "setLockMode" -> self[0];
                    case "getResultList" -> List.of(device);
                    case "toString" -> "active-device-query";
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        return (TypedQuery<IdentityDevice>) self[0];
    }

}
