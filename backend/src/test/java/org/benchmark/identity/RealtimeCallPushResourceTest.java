package org.benchmark.identity;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.junit.QuarkusTestProfile;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;

@QuarkusTest
@TestProfile(RealtimeCallPushResourceTest.Profile.class)
class RealtimeCallPushResourceTest {
    private static final String ADMIN_TOKEN =
            "realtime-call-push-test-admin-token-long-enough";
    private static final UUID IDENTITY_ID =
            UUID.fromString("00000000-0000-4000-8000-000000000101");
    private static final UUID DEVICE_ID =
            UUID.fromString("00000000-0000-4000-8000-000000000102");

    @Inject
    DataSource dataSource;

    @BeforeEach
    void prepareDatabase() throws Exception {
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement()) {
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS identidad_dispositivos (
                        dispositivo_id UUID PRIMARY KEY,
                        identidad_id UUID NOT NULL,
                        clave_publica_firma_dispositivo BINARY(32) NOT NULL,
                        clave_publica_cifrado_dispositivo BINARY(32),
                        algoritmo_firma VARCHAR(32) NOT NULL,
                        nombre_dispositivo VARCHAR(120),
                        tipo_dispositivo VARCHAR(20) NOT NULL,
                        estado VARCHAR(32) NOT NULL,
                        autorizado_por_dispositivo_id UUID,
                        fecha_autorizacion TIMESTAMP WITH TIME ZONE,
                        fecha_creacion TIMESTAMP WITH TIME ZONE NOT NULL,
                        fecha_revocacion TIMESTAMP WITH TIME ZONE
                    )
                    """);
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS dispositivo_push_endpoints (
                        endpoint_push_id UUID PRIMARY KEY,
                        dispositivo_id UUID NOT NULL,
                        proveedor VARCHAR(20) NOT NULL,
                        token_cifrado VARBINARY NOT NULL,
                        fecha_creacion TIMESTAMP WITH TIME ZONE NOT NULL,
                        fecha_actualizacion TIMESTAMP WITH TIME ZONE NOT NULL,
                        fecha_revocacion TIMESTAMP WITH TIME ZONE
                    )
                    """);
            statement.executeUpdate("DELETE FROM dispositivo_push_endpoints");
            statement.executeUpdate("DELETE FROM identidad_dispositivos");
        }
        insertDevice(IDENTITY_ID, DEVICE_ID, "ACTIVE", null);
    }

    @Test
    void returnsOnlyActiveFcmDevicesBoundToRequestedIdentity() throws Exception {
        UUID revokedDevice = UUID.fromString("00000000-0000-4000-8000-000000000103");
        UUID otherIdentityDevice = UUID.fromString("00000000-0000-4000-8000-000000000104");
        insertDevice(IDENTITY_ID, revokedDevice, "REVOKED", null);
        insertDevice(UUID.fromString("00000000-0000-4000-8000-000000000105"),
                otherIdentityDevice, "ACTIVE", null);
        insertEndpoint(DEVICE_ID, null);
        insertEndpoint(revokedDevice, null);
        insertEndpoint(otherIdentityDevice, null);

        given()
                .header("Authorization", "Bearer " + ADMIN_TOKEN)
                .contentType("application/json")
                .body(Map.of("identityId", IDENTITY_ID))
                .post("/api/internal/realtime/call-targets")
                .then()
                .statusCode(200)
                .body("deviceIds", contains(DEVICE_ID.toString()));

        given()
                .header("Authorization", "Bearer invalid-admin-token")
                .contentType("application/json")
                .body(Map.of("identityId", IDENTITY_ID))
                .post("/api/internal/realtime/call-targets")
                .then()
                .statusCode(401);
    }

    @Test
    void excludesRevokedPushEndpoints() throws Exception {
        insertEndpoint(DEVICE_ID, Instant.now());

        given()
                .header("Authorization", "Bearer " + ADMIN_TOKEN)
                .contentType("application/json")
                .body(Map.of("identityId", IDENTITY_ID))
                .post("/api/internal/realtime/call-targets")
                .then()
                .statusCode(200)
                .body("deviceIds", empty());
    }

    private void insertDevice(UUID identityId, UUID deviceId, String status, Instant revokedAt)
            throws Exception {
        Instant now = Instant.now();
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement("""
                     INSERT INTO identidad_dispositivos (
                         dispositivo_id, identidad_id, clave_publica_firma_dispositivo,
                         algoritmo_firma, tipo_dispositivo, estado,
                         fecha_autorizacion, fecha_creacion, fecha_revocacion
                     ) VALUES (?, ?, ?, 'Ed25519', 'ANDROID', ?, ?, ?, ?)
                     """)) {
            statement.setObject(1, deviceId);
            statement.setObject(2, identityId);
            statement.setBytes(3, new byte[32]);
            statement.setString(4, status);
            statement.setObject(5, OffsetDateTime.ofInstant(now, ZoneOffset.UTC));
            statement.setObject(6, OffsetDateTime.ofInstant(now, ZoneOffset.UTC));
            statement.setObject(
                    7,
                    revokedAt == null ? null : OffsetDateTime.ofInstant(revokedAt, ZoneOffset.UTC));
            statement.executeUpdate();
        }
    }

    private void insertEndpoint(UUID deviceId, Instant revokedAt) throws Exception {
        Instant now = Instant.now();
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement("""
                     INSERT INTO dispositivo_push_endpoints (
                         endpoint_push_id, dispositivo_id, proveedor, token_cifrado,
                         fecha_creacion, fecha_actualizacion, fecha_revocacion
                     ) VALUES (?, ?, 'FCM', ?, ?, ?, ?)
                     """)) {
            statement.setObject(1, UUID.randomUUID());
            statement.setObject(2, deviceId);
            statement.setBytes(3, new byte[] {1});
            statement.setObject(4, OffsetDateTime.ofInstant(now, ZoneOffset.UTC));
            statement.setObject(5, OffsetDateTime.ofInstant(now, ZoneOffset.UTC));
            statement.setObject(
                    6,
                    revokedAt == null ? null : OffsetDateTime.ofInstant(revokedAt, ZoneOffset.UTC));
            statement.executeUpdate();
        }
    }

    public static class Profile implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of(
                    "realtime.admin.token", ADMIN_TOKEN,
                    "quarkus.http.test-port", "0",
                    "quarkus.datasource.jdbc.url",
                    "jdbc:h2:mem:realtime-call-push;DB_CLOSE_DELAY=-1",
                    "quarkus.hibernate-orm.schema-management.strategy", "none");
        }
    }
}
