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

    public void disconnect(UUID identityId, UUID deviceId) {
        if (identityId == null || deviceId == null
                || realtimeAdminToken == null || realtimeAdminToken.isEmpty()) {
            return;
        }
        String token = realtimeAdminToken.get();
        if (token.length() < 32) return;
        URI uri;
        try {
            uri = URI.create(realtimeBaseUrl.trim()).resolve(
                    "/admin/v1/devices/" + identityId + "/" + deviceId + "/disconnect");
        } catch (RuntimeException exception) {
            LOG.warn("Realtime revocation URL is invalid");
            return;
        }
        try {
            HttpResponse<Void> response = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(3))
                    .build()
                    .send(
                            HttpRequest.newBuilder(uri)
                                    .timeout(Duration.ofSeconds(5))
                                    .header("Authorization", "Bearer " + token)
                                    .POST(HttpRequest.BodyPublishers.noBody())
                                    .build(),
                            HttpResponse.BodyHandlers.discarding());
            if (response.statusCode() >= 300) {
                LOG.warnf("Realtime revocation returned HTTP %d", response.statusCode());
            }
        } catch (Exception exception) {
            LOG.warn("Realtime revocation could not reach the gateway");
        }
    }
}
