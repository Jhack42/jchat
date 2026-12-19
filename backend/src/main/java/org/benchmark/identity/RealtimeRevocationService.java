package org.benchmark.identity;

import jakarta.enterprise.context.ApplicationScoped;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

@ApplicationScoped
public class RealtimeRevocationService {
    private static final Logger LOG = Logger.getLogger(RealtimeRevocationService.class);

    @ConfigProperty(name = "realtime.admin.base-url", defaultValue = "http://127.0.0.1:9020")
    String realtimeBaseUrl;

    @ConfigProperty(name = "realtime.admin.token")
    Optional<String> realtimeAdminToken = Optional.empty();

    public record RevocationResult(
            boolean gatewayReached,
            int disconnected,
            int httpStatus,
            String response,
            boolean adminTokenConfigured,
            String baseUrl,
            String reason) {
        public static RevocationResult skipped() {
            return new RevocationResult(
                    false,
                    0,
                    0,
                    "gateway not configured",
                    false,
                    "http://127.0.0.1:9020",
                    "gateway not configured");
        }
    }

    public RevocationResult disconnect(UUID identityId, UUID deviceId) {
        if (identityId == null || deviceId == null
                || realtimeAdminToken == null || realtimeAdminToken.isEmpty()) {
            LOG.warnf(
                    "Realtime revocation skipped: identityId=%s deviceId=%s adminTokenConfigured=%s baseUrl=%s",
                    identityId,
                    deviceId,
                    realtimeAdminToken != null && !realtimeAdminToken.isEmpty(),
                    realtimeBaseUrl);
            return RevocationResult.skipped();
        }
        String token = realtimeAdminToken.get();
        if (token.length() < 32) {
            LOG.warnf("Realtime revocation skipped: admin token length=%d baseUrl=%s", token.length(), realtimeBaseUrl);
            return new RevocationResult(false, 0, 0, "admin token too short", true, realtimeBaseUrl, "admin token too short");
        }
        URI uri;
        try {
            uri = URI.create(realtimeBaseUrl.trim()).resolve(
                    "/admin/v1/devices/" + identityId + "/" + deviceId + "/disconnect");
        } catch (RuntimeException exception) {
            LOG.warnf("Realtime revocation URL is invalid: baseUrl=%s", realtimeBaseUrl);
            return new RevocationResult(false, 0, 0, "invalid base URL", true, realtimeBaseUrl, "invalid base URL");
        }
        try {
            HttpResponse<String> response = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(3))
                    .build()
                    .send(
                            HttpRequest.newBuilder(uri)
                                    .timeout(Duration.ofSeconds(5))
                                    .header("Authorization", "Bearer " + token)
                                    .POST(HttpRequest.BodyPublishers.noBody())
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 300) {
                LOG.warnf(
                        "Realtime revocation failed: identityId=%s deviceId=%s endpoint=%s httpStatus=%d response=%s",
                        identityId,
                        deviceId,
                        uri,
                        response.statusCode(),
                        response.body());
                return new RevocationResult(
                        true,
                        0,
                        response.statusCode(),
                        response.body(),
                        true,
                        realtimeBaseUrl,
                        "gateway returned an error");
            }
            LOG.infof(
                    "Realtime revocation sent: identityId=%s deviceId=%s endpoint=%s httpStatus=%d response=%s",
                    identityId,
                    deviceId,
                    uri,
                    response.statusCode(),
                    response.body());
            java.util.regex.Matcher matcher = java.util.regex.Pattern
                    .compile("\\\"disconnected\\\"\\s*:\\s*(\\d+)")
                    .matcher(response.body());
            int disconnected = matcher.find() ? Integer.parseInt(matcher.group(1)) : 0;
            return new RevocationResult(
                    true,
                    disconnected,
                    response.statusCode(),
                    response.body(),
                    true,
                    realtimeBaseUrl,
                    disconnected > 0
                            ? "gateway disconnected the frontend"
                            : "gateway accepted revocation but frontend socket was not active");
        } catch (Exception exception) {
            LOG.warnf(
                    exception,
                    "Realtime revocation could not reach gateway: identityId=%s deviceId=%s endpoint=%s",
                    identityId,
                    deviceId,
                    uri);
            return new RevocationResult(
                    false,
                    0,
                    0,
                    exception.getClass().getSimpleName() + ": " + exception.getMessage(),
                    true,
                    realtimeBaseUrl,
                    "gateway unreachable");
        }
    }

    public RevocationResult notLinked() {
        boolean configured = realtimeAdminToken != null
                && realtimeAdminToken.isPresent()
                && realtimeAdminToken.get().length() >= 32;
        return new RevocationResult(
                false,
                0,
                0,
                "session has no linked web IdentityDevice",
                configured,
                realtimeBaseUrl,
                "la sesión no tiene dispositivo Web vinculado");
    }
}
