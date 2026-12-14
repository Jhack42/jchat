package org.benchmark.controller.admin;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RealtimeAdminResourceTest {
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
}
