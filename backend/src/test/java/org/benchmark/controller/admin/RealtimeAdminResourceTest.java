package org.benchmark.controller.admin;

import com.sun.net.httpserver.HttpServer;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;
import org.benchmark.auth.AuthService;
import org.benchmark.auth.UserAccount;
import org.benchmark.controller.login.AuthControllerSupport;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RealtimeAdminResourceTest {
    private static final String VALID_TOKEN = "a".repeat(32);
    private static final String STATUS_JSON = """
            {"status":"ready","instanceId":"%s","activeConnections":0,"observedAt":1000,
             "persistenceMode":"NONE","pendingMessages":0,"pendingBytes":0,"queues":0,
             "expiredMessages":0,"capacityRejections":0}
            """.formatted(UUID.randomUUID());

    @Test
    void validatesConnectionListCountsAndUniqueIds() {
        UUID instanceId = UUID.randomUUID();
        UUID connectionId = UUID.randomUUID();
        UUID identityId = UUID.randomUUID();
        UUID deviceId = UUID.randomUUID();
        long observedAt = 2_000;
        var connection = new RealtimeAdminResource.RustConnectionInfo(
                connectionId,
                "42",
                "alice",
                identityId,
                "jchat:identity:v1:ed25519-sha256:" + "A".repeat(43),
                deviceId,
                "Android",
                "auth-session-1",
                "realtime-jti-1",
                "ANDROID",
                1_000,
                1_500,
                "CONNECTED");
        var valid = new RealtimeAdminResource.RustConnections(
                instanceId,
                observedAt,
                new RealtimeAdminResource.RustSummary(1, 1, 1, 1),
                List.of(connection));
        var invalidCounts = new RealtimeAdminResource.RustConnections(
                instanceId,
                observedAt,
                new RealtimeAdminResource.RustSummary(2, 1, 1, 1),
                List.of(connection));

        assertTrue(RealtimeAdminResource.isValidConnections(valid));
        assertFalse(RealtimeAdminResource.isValidConnections(invalidCounts));
    }

    @Test
    void rejectsNonCanonicalIdentityReferences() {
        var connection = new RealtimeAdminResource.RustConnectionInfo(
                UUID.randomUUID(),
                null,
                null,
                UUID.randomUUID(),
                "jchat:identity:v1:ed25519-sha256:" + "A".repeat(42) + "B",
                UUID.randomUUID(),
                null,
                null,
                null,
                null,
                1_000,
                1_000,
                "CONNECTED");

        assertFalse(RealtimeAdminResource.isValidConnection(connection));
    }

    @Test
    void missingAdminTokenReturns503WithoutCallingRust() throws IOException {
        AtomicInteger requests = new AtomicInteger();
        HttpServer rust = rustServer(200, requests, new AtomicReference<>());
        try {
            RealtimeAdminResource resource = resource(Optional.empty(), rust.getAddress().getPort(), true, true);

            Response response = resource.status(null);

            assertEquals(503, response.getStatus());
            assertEquals(0, requests.get());
        } finally {
            rust.stop(0);
        }
    }

    @Test
    void validAdminTokenIsForwardedAndRustResponseIsAccepted() throws IOException {
        AtomicInteger requests = new AtomicInteger();
        AtomicReference<String> authorization = new AtomicReference<>();
        HttpServer rust = rustServer(200, requests, authorization);
        try {
            RealtimeAdminResource resource = resource(
                    Optional.of(VALID_TOKEN), rust.getAddress().getPort(), true, true);

            Response response = resource.status(null);

            assertEquals(200, response.getStatus());
            assertEquals(1, requests.get());
            assertEquals("Bearer " + VALID_TOKEN, authorization.get());
        } finally {
            rust.stop(0);
        }
    }

    @Test
    void invalidTokenFormatIsRejectedWithoutCallingRust() throws IOException {
        AtomicInteger requests = new AtomicInteger();
        HttpServer rust = rustServer(200, requests, new AtomicReference<>());
        try {
            RealtimeAdminResource resource = resource(
                    Optional.of("short"), rust.getAddress().getPort(), true, true);

            Response response = resource.status(null);

            assertEquals(503, response.getStatus());
            assertEquals(0, requests.get());
        } finally {
            rust.stop(0);
        }
    }

    @Test
    void wrongButWellFormedTokenIsSentAndRustRejectionIsPassedThrough() throws IOException {
        AtomicInteger requests = new AtomicInteger();
        AtomicReference<String> authorization = new AtomicReference<>();
        HttpServer rust = rustServer(401, requests, authorization);
        try {
            RealtimeAdminResource resource = resource(
                    Optional.of("b".repeat(32)), rust.getAddress().getPort(), true, true);

            Response response = resource.status(null);

            assertEquals(401, response.getStatus());
            assertEquals(1, requests.get());
            assertEquals("Bearer " + "b".repeat(32), authorization.get());
            assertEquals(
                    "{\"error\":\"invalid_admin_token\"}",
                    new String(response.readEntity(byte[].class), StandardCharsets.UTF_8));
        } finally {
            rust.stop(0);
        }
    }

    @Test
    void rustConfigurationErrorIsPassedThroughUnmodified() throws IOException {
        AtomicInteger requests = new AtomicInteger();
        HttpServer rust = rustServer(503, requests, new AtomicReference<>());
        try {
            RealtimeAdminResource resource = resource(
                    Optional.of(VALID_TOKEN), rust.getAddress().getPort(), true, true);

            Response response = resource.status(null);

            assertEquals(503, response.getStatus());
            assertEquals(1, requests.get());
            assertEquals(
                    "{\"error\":\"admin_token_not_configured\"}",
                    new String(response.readEntity(byte[].class), StandardCharsets.UTF_8));
        } finally {
            rust.stop(0);
        }
    }

    @Test
    void endpointStillRequiresAnAuthenticatedAdministratorBeforeCallingRust() throws IOException {
        AtomicInteger requests = new AtomicInteger();
        HttpServer rust = rustServer(200, requests, new AtomicReference<>());
        try {
            RealtimeAdminResource unauthenticated = resource(
                    Optional.of(VALID_TOKEN), rust.getAddress().getPort(), false, false);
            RealtimeAdminResource nonAdministrator = resource(
                    Optional.of(VALID_TOKEN), rust.getAddress().getPort(), true, false);

            assertEquals(401, unauthenticated.status(null).getStatus());
            assertEquals(403, nonAdministrator.status(null).getStatus());
            assertEquals(0, requests.get());
        } finally {
            rust.stop(0);
        }
    }

    private static HttpServer rustServer(
            int status, AtomicInteger requests, AtomicReference<String> authorization) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/admin/v1/status", exchange -> {
            requests.incrementAndGet();
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] body = (status == 200
                    ? STATUS_JSON
                    : status == 401
                            ? "{\"error\":\"invalid_admin_token\"}"
                            : "{\"error\":\"admin_token_not_configured\"}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, body.length);
            try (var output = exchange.getResponseBody()) {
                output.write(body);
            }
        });
        server.start();
        return server;
    }

    private static RealtimeAdminResource resource(
            Optional<String> token, int rustPort, boolean authenticated, boolean administrator) {
        RealtimeAdminResource resource = new RealtimeAdminResource();
        resource.objectMapper = JsonMapper.builder().build();
        resource.realtimeAdminToken = token;
        resource.realtimeBaseUrl = "http://127.0.0.1:" + rustPort;
        resource.auth = new AuthService() {
            @Override
            public Optional<UserAccount> currentUser(String sessionToken) {
                if (!authenticated) return Optional.empty();
                UserAccount user = new UserAccount();
                user.id = 1L;
                return Optional.of(user);
            }

            @Override
            public boolean isAdministrator(long userId) {
                return administrator;
            }
        };
        resource.authSupport = new AuthControllerSupport() {
            @Override
            public String tokenFrom(HttpHeaders headers) {
                return "test-session";
            }
        };
        resource.initializeClient();
        return resource;
    }
}
