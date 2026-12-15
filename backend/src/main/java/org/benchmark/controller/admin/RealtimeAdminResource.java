package org.benchmark.controller.admin;

import io.smallrye.common.annotation.Blocking;
import jakarta.annotation.PostConstruct;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.benchmark.auth.AuthService;
import org.benchmark.auth.UserAccount;
import org.benchmark.controller.login.AuthControllerSupport;
import org.eclipse.microprofile.config.Config;
import org.eclipse.microprofile.config.ConfigValue;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Base64;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Path("/api/admin/realtime")
@Produces(MediaType.APPLICATION_JSON)
@Blocking
public class RealtimeAdminResource {
    private static final int MAX_RESPONSE_BYTES = 1_048_576;
    private static final String IDENTITY_REF_PREFIX = "jchat:identity:v1:ed25519-sha256:";

    @Inject
    AuthService auth;

    @Inject
    AuthControllerSupport authSupport;

    @Inject
    ObjectMapper objectMapper;

    @Inject
    Config config;

    @ConfigProperty(name = "realtime.admin.base-url", defaultValue = "http://127.0.0.1:9020")
    String realtimeBaseUrl;

    @ConfigProperty(name = "realtime.admin.token")
    Optional<String> realtimeAdminToken = Optional.empty();

    private HttpClient httpClient;

    @PostConstruct
    void initializeClient() {
        httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3))
                .build();
    }

    @GET
    @Path("/status")
    public Response status(@Context HttpHeaders headers) {
        Response authorization = authorize(headers);
        if (authorization != null) return authorization;
        return get("/admin/v1/status", RustStatus.class, RealtimeAdminResource::isValidStatus);
    }

    @GET
    @Path("/connections")
    public Response connections(@Context HttpHeaders headers) {
        Response authorization = authorize(headers);
        if (authorization != null) return authorization;
        return get("/admin/v1/connections", RustConnections.class,
                RealtimeAdminResource::isValidConnections);
    }

    @GET
    @Path("/connections/{connectionId}")
    public Response connection(
            @PathParam("connectionId") String connectionId,
            @Context HttpHeaders headers) {
        Response authorization = authorize(headers);
        if (authorization != null) return authorization;
        UUID parsedId;
        try {
            parsedId = UUID.fromString(connectionId);
        } catch (IllegalArgumentException exception) {
            return error(400, "Identificador de conexión inválido.");
        }
        return get("/admin/v1/connections/" + parsedId, RustConnection.class,
                response -> response != null
                        && response.instanceId() != null
                        && isValidConnection(response.connection()));
    }

    private Response authorize(HttpHeaders headers) {
        Optional<UserAccount> current = auth.currentUser(authSupport.tokenFrom(headers));
        if (current.isEmpty()) {
            return error(401, "Debes iniciar sesión para consultar las conexiones Realtime.");
        }
        if (!auth.isAdministrator(current.get().id)) {
            return error(403, "Solo un administrador puede consultar las conexiones Realtime.");
        }
        return null;
    }

    private <T> Response get(String path, Class<T> responseType, Validator<T> validator) {
        Optional<String> configuredToken = realtimeAdminToken;
        if (configuredToken == null || configuredToken.isEmpty()) {
            if (isAdminTokenExplicitlyEmpty()) {
                return error(503, "REALTIME_ADMIN_TOKEN está configurado vacío.");
            }
            return error(503, "La consulta administrativa de Realtime no está configurada.");
        }
        String adminToken = configuredToken.get();
        if (!isValidAdminToken(adminToken)) {
            return error(503, "REALTIME_ADMIN_TOKEN no cumple los requisitos de formato.");
        }

        URI uri;
        try {
            uri = resolveRealtimeUri(path);
        } catch (IllegalArgumentException exception) {
            return error(503, "La URL interna de Realtime no es válida o no es segura.");
        }

        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(5))
                .header("Accept", "application/json")
                .header("Authorization", "Bearer " + adminToken)
                .GET()
                .build();

        HttpResponse<byte[]> upstream;
        try {
            upstream = httpClient.send(request, HttpResponse.BodyHandlers.ofByteArray());
        } catch (java.net.http.HttpTimeoutException exception) {
            return error(503, "El gateway Rust Realtime no respondió a tiempo.");
        } catch (IOException exception) {
            return error(503, "No se pudo conectar con el gateway Rust Realtime.");
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return error(503, "Se interrumpió la consulta al gateway Rust Realtime.");
        }

        if (upstream.body().length > MAX_RESPONSE_BYTES) {
            return error(502, "La respuesta del gateway Rust Realtime excede el tamaño permitido.");
        }
        if (upstream.statusCode() != 200) {
            return rustResponse(upstream, upstream.statusCode());
        }

        T result;
        try {
            result = objectMapper.readValue(upstream.body(), responseType);
        } catch (JacksonException exception) {
            return rustResponse(upstream, 502);
        }
        if (!validator.isValid(result)) {
            return rustResponse(upstream, 502);
        }
        return Response.ok(result)
                .header("Cache-Control", "no-store")
                .build();
    }

    private static Response rustResponse(HttpResponse<byte[]> upstream, int status) {
        String contentType = upstream.headers()
                .firstValue("Content-Type")
                .orElse(MediaType.TEXT_PLAIN);
        return Response.status(status)
                .entity(upstream.body())
                .header("Content-Type", contentType)
                .header("Cache-Control", "no-store")
                .build();
    }

    private boolean isAdminTokenExplicitlyEmpty() {
        if (config == null) return false;
        ConfigValue tokenConfig = config.getConfigValue("realtime.admin.token");
        return tokenConfig.getRawValue() != null && tokenConfig.getRawValue().isEmpty();
    }

    private static boolean isValidAdminToken(String token) {
        return token.getBytes(java.nio.charset.StandardCharsets.UTF_8).length >= 32
                && token.chars().noneMatch(character -> character <= 0x20 || character > 0x7e);
    }

    private URI resolveRealtimeUri(String path) {
        URI base = URI.create(realtimeBaseUrl);
        String scheme = base.getScheme();
        String host = base.getHost();
        boolean localHttpHost = "localhost".equalsIgnoreCase(host)
                || "127.0.0.1".equals(host)
                || "[::1]".equals(host)
                || "::1".equals(host);
        if (scheme == null
                || host == null
                || (!"https".equalsIgnoreCase(scheme)
                    && !("http".equalsIgnoreCase(scheme) && localHttpHost))
                || base.getUserInfo() != null
                || base.getQuery() != null
                || base.getFragment() != null
                || (base.getPath() != null && !base.getPath().isEmpty() && !"/".equals(base.getPath()))) {
            throw new IllegalArgumentException("Invalid internal Realtime URL");
        }
        return base.resolve(path);
    }

    static boolean isValidStatus(RustStatus status) {
        return status != null
                && "ready".equals(status.status())
                && status.instanceId() != null
                && status.activeConnections() >= 0
                && status.observedAt() > 0
                && Set.of("NONE", "RAM").contains(status.persistenceMode())
                && status.pendingMessages() >= 0
                && status.pendingBytes() >= 0
                && status.queues() >= 0
                && status.expiredMessages() >= 0
                && status.capacityRejections() >= 0;
    }

    static boolean isValidConnections(RustConnections response) {
        if (response == null
                || response.instanceId() == null
                || response.observedAt() <= 0
                || response.summary() == null
                || response.connections() == null
                || response.connections().size() > 100_000) {
            return false;
        }

        Set<UUID> connectionIds = new HashSet<>();
        Set<String> userIds = new HashSet<>();
        Set<UUID> deviceIds = new HashSet<>();
        Set<String> sessionIds = new HashSet<>();
        for (RustConnectionInfo connection : response.connections()) {
            if (!isValidConnection(connection)
                    || isTooFarInFuture(connection.connectedAt(), response.observedAt())
                    || connection.lastActivityAt() < connection.connectedAt()
                    || isTooFarInFuture(connection.lastActivityAt(), response.observedAt())
                    || !connectionIds.add(connection.connectionId())) {
                return false;
            }
            if (connection.userId() != null) userIds.add(connection.userId());
            deviceIds.add(connection.deviceId());
            if (connection.sessionId() != null) sessionIds.add(connection.sessionId());
        }

        RustSummary summary = response.summary();
        return summary.activeConnections() == response.connections().size()
                && summary.uniqueUsers() == userIds.size()
                && summary.connectedDevices() == deviceIds.size()
                && summary.activeSessions() == sessionIds.size();
    }

    static boolean isValidConnection(RustConnectionInfo connection) {
        return connection != null
                && connection.connectionId() != null
                && connection.identityId() != null
                && connection.deviceId() != null
                && positiveDecimal(connection.userId())
                && validText(connection.username(), 100)
                && validIdentityRef(connection.identityRef())
                && validText(connection.deviceName(), 120)
                && validText(connection.sessionId(), 128)
                && validText(connection.jti(), 128)
                && validText(connection.platform(), 20)
                && connection.connectedAt() > 0
                && connection.lastActivityAt() > 0
                && "CONNECTED".equals(connection.state());
    }

    private static boolean positiveDecimal(String value) {
        if (value == null) return true;
        if (value.isEmpty() || value.length() > 19
                || !value.chars().allMatch(character -> character >= '0' && character <= '9')) {
            return false;
        }
        try {
            return Long.parseLong(value) > 0;
        } catch (NumberFormatException exception) {
            return false;
        }
    }

    private static boolean isTooFarInFuture(long timestamp, long observedAt) {
        return timestamp > observedAt && timestamp - observedAt > 30_000;
    }

    private static boolean validText(String value, int maxLength) {
        return value == null || (value.length() <= maxLength
                && value.chars().noneMatch(Character::isISOControl));
    }

    private static boolean validIdentityRef(String value) {
        if (value == null) return true;
        if (!value.startsWith(IDENTITY_REF_PREFIX)) return false;
        String fingerprint = value.substring(IDENTITY_REF_PREFIX.length());
        if (fingerprint.length() != 43
                || !fingerprint.chars().allMatch(character ->
                        (character >= 'A' && character <= 'Z')
                                || (character >= 'a' && character <= 'z')
                                || (character >= '0' && character <= '9')
                                || character == '_' || character == '-')) {
            return false;
        }
        try {
            byte[] decoded = Base64.getUrlDecoder().decode(fingerprint);
            return decoded.length == 32
                    && Base64.getUrlEncoder().withoutPadding().encodeToString(decoded).equals(fingerprint);
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }

    private static Response error(int status, String message) {
        return Response.status(status)
                .entity(Map.of("success", false, "message", message))
                .header("Cache-Control", "no-store")
                .type(MediaType.APPLICATION_JSON)
                .build();
    }

    @FunctionalInterface
    private interface Validator<T> {
        boolean isValid(T value);
    }

    public record RustStatus(
            String status,
            UUID instanceId,
            int activeConnections,
            long observedAt,
            String persistenceMode,
            int pendingMessages,
            long pendingBytes,
            int queues,
            long expiredMessages,
            long capacityRejections) {
    }

    public record RustSummary(
            int activeConnections,
            int uniqueUsers,
            int connectedDevices,
            int activeSessions) {
    }

    public record RustConnections(
            UUID instanceId,
            long observedAt,
            RustSummary summary,
            java.util.List<RustConnectionInfo> connections) {
    }

    public record RustConnection(UUID instanceId, RustConnectionInfo connection) {
    }

    public record RustConnectionInfo(
            UUID connectionId,
            String userId,
            String username,
            UUID identityId,
            String identityRef,
            UUID deviceId,
            String deviceName,
            String sessionId,
            String jti,
            String platform,
            long connectedAt,
            long lastActivityAt,
            String state) {
    }
}
