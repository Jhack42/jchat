package org.benchmark.identity;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.junit.QuarkusTestProfile;
import jakarta.inject.Inject;
import io.restassured.response.Response;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.is;

@QuarkusTest
@TestProfile(RealtimeAuthorizationEndpointTest.Profile.class)
class RealtimeAuthorizationEndpointTest {
    private static final String ADMIN_TOKEN = "endpoint-test-admin-token";
    private static final String SESSION_ID = "endpoint-test-session";
    private static final UUID IDENTITY_ID = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID DEVICE_ID = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final byte[] SIGNING_KEY = new byte[32];

    @Inject
    DataSource dataSource;

    @BeforeEach
    void prepareDatabase() throws Exception {
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement()) {
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS identidades (
                        identidad_id UUID PRIMARY KEY,
                        clave_publica_identidad BINARY(32) NOT NULL,
                        algoritmo_clave VARCHAR(32) NOT NULL,
                        huella BINARY(32) NOT NULL,
                        nombre_visible VARCHAR(80),
                        estado VARCHAR(32) NOT NULL,
                        fecha_creacion TIMESTAMP WITH TIME ZONE NOT NULL,
                        fecha_actualizacion TIMESTAMP WITH TIME ZONE NOT NULL
                    )
                    """);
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
                    CREATE TABLE IF NOT EXISTS auth_sessions (
                        jti VARCHAR(36) PRIMARY KEY,
                        user_id BIGINT NOT NULL,
                        identidad_id UUID,
                        dispositivo_id UUID,
                        expires_at TIMESTAMP NOT NULL,
                        revoked BOOLEAN NOT NULL,
                        device_name VARCHAR(120),
                        device_type VARCHAR(20),
                        created_at TIMESTAMP NOT NULL
                    )
                    """);
            statement.executeUpdate("DELETE FROM auth_sessions");
            statement.executeUpdate("DELETE FROM identidad_dispositivos");
            statement.executeUpdate("DELETE FROM identidades");
        }
        insertAuthorizedDevice("ACTIVE", false);
    }

    @Test
    void acceptsRegisteredSigningKeyAndReturnsRustCompatibleBody() {
        givenAuthorization(request(IDENTITY_ID, DEVICE_ID, SESSION_ID, encoded(SIGNING_KEY)))
                .then()
                .statusCode(200)
                .contentType("application/json")
                .body("authorized", is(true))
                .body("reason", is("authorized"));
    }

    @Test
    void acceptsTheLegacyCamelCaseRequestNames() {
        givenAuthorization(Map.of(
                "identityId", IDENTITY_ID,
                "deviceId", DEVICE_ID,
                "sessionId", SESSION_ID,
                "deviceSigningPublicKey", encoded(SIGNING_KEY)))
                .then()
                .statusCode(200)
                .body("authorized", is(true));
    }

    @Test
    void rejectsAnotherWellFormedSigningKey() {
        byte[] otherKey = SIGNING_KEY.clone();
        otherKey[0] = 1;
        givenAuthorization(request(IDENTITY_ID, DEVICE_ID, SESSION_ID, encoded(otherKey)))
                .then()
                .statusCode(403)
                .body("authorized", is(false))
                .body("reason", is("device_signing_key_mismatch"));
    }

    @Test
    void rejectsMalformedSigningKey() {
        givenAuthorization(request(IDENTITY_ID, DEVICE_ID, SESSION_ID, "not-a-key"))
                .then()
                .statusCode(400)
                .body("authorized", is(false))
                .body("reason", is("invalid_device_signing_key"));
    }

    @Test
    void rejectsRevokedDevice() throws Exception {
        updateDeviceStatus("REVOKED");
        givenAuthorization(request(IDENTITY_ID, DEVICE_ID, SESSION_ID, encoded(SIGNING_KEY)))
                .then()
                .statusCode(403)
                .body("authorized", is(false))
                .body("reason", is("device_revoked"));
    }

    @Test
    void rejectsRevokedSession() throws Exception {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "UPDATE auth_sessions SET revoked = TRUE WHERE jti = ?")) {
            statement.setString(1, SESSION_ID);
            statement.executeUpdate();
        }
        givenAuthorization(request(IDENTITY_ID, DEVICE_ID, SESSION_ID, encoded(SIGNING_KEY)))
                .then()
                .statusCode(403)
                .body("authorized", is(false))
                .body("reason", is("session_revoked"));
    }

    @Test
    void rejectsUnknownDevice() {
        givenAuthorization(request(
                IDENTITY_ID,
                UUID.fromString("00000000-0000-4000-8000-000000000099"),
                SESSION_ID,
                encoded(SIGNING_KEY)))
                .then()
                .statusCode(404)
                .body("authorized", is(false))
                .body("reason", is("device_not_found"));
    }

    @Test
    void rejectsUnknownIdentity() {
        givenAuthorization(request(
                UUID.fromString("00000000-0000-4000-8000-000000000098"),
                DEVICE_ID,
                SESSION_ID,
                encoded(SIGNING_KEY)))
                .then()
                .statusCode(404)
                .body("authorized", is(false))
                .body("reason", is("identity_not_found"));
    }

    @Test
    void rejectsADeviceBoundToAnotherIdentity() throws Exception {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "UPDATE identidad_dispositivos SET identidad_id = ? WHERE dispositivo_id = ?")) {
            statement.setObject(1, UUID.fromString("00000000-0000-4000-8000-000000000097"));
            statement.setObject(2, DEVICE_ID);
            statement.executeUpdate();
        }
        givenAuthorization(request(IDENTITY_ID, DEVICE_ID, SESSION_ID, encoded(SIGNING_KEY)))
                .then()
                .statusCode(403)
                .body("authorized", is(false))
                .body("reason", is("device_identity_mismatch"));
    }

    private static Response givenAuthorization(
            Map<String, Object> request
    ) {
        return given()
                .header("Authorization", "Bearer " + ADMIN_TOKEN)
                .contentType("application/json")
                .body(request)
                .post("/api/identities/realtime/authorization");
    }

    private static Map<String, Object> request(
            UUID identityId,
            UUID deviceId,
            String sessionId,
            String signingKey
    ) {
        return Map.of(
                "identity_id", identityId,
                "device_id", deviceId,
                "session_id", sessionId,
                "device_signing_public_key", signingKey);
    }

    private void insertAuthorizedDevice(String deviceStatus, boolean sessionRevoked) throws Exception {
        Instant now = Instant.now();
        try (Connection connection = dataSource.getConnection()) {
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO identidades (
                        identidad_id, clave_publica_identidad, algoritmo_clave, huella,
                        nombre_visible, estado, fecha_creacion, fecha_actualizacion
                    ) VALUES (?, ?, 'Ed25519', ?, 'Test identity', 'ACTIVE', ?, ?)
                    """)) {
                statement.setObject(1, IDENTITY_ID);
                statement.setBytes(2, SIGNING_KEY);
                statement.setBytes(3, SIGNING_KEY);
                statement.setObject(4, OffsetDateTime.ofInstant(now, ZoneOffset.UTC));
                statement.setObject(5, OffsetDateTime.ofInstant(now, ZoneOffset.UTC));
                statement.executeUpdate();
            }
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO identidad_dispositivos (
                        dispositivo_id, identidad_id, clave_publica_firma_dispositivo,
                        algoritmo_firma, nombre_dispositivo, tipo_dispositivo, estado,
                        fecha_autorizacion, fecha_creacion
                    ) VALUES (?, ?, ?, 'Ed25519', 'Test device', 'WEB', ?, ?, ?)
                    """)) {
                statement.setObject(1, DEVICE_ID);
                statement.setObject(2, IDENTITY_ID);
                statement.setBytes(3, SIGNING_KEY);
                statement.setString(4, deviceStatus);
                statement.setObject(5, OffsetDateTime.ofInstant(now, ZoneOffset.UTC));
                statement.setObject(6, OffsetDateTime.ofInstant(now, ZoneOffset.UTC));
                statement.executeUpdate();
            }
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO auth_sessions (
                        jti, user_id, identidad_id, dispositivo_id, expires_at, revoked,
                        device_name, device_type, created_at
                    ) VALUES (?, 1, ?, ?, ?, ?, 'Test device', 'WEB', ?)
                    """)) {
                statement.setString(1, SESSION_ID);
                statement.setObject(2, IDENTITY_ID);
                statement.setObject(3, DEVICE_ID);
                statement.setObject(4, LocalDateTime.now().plusHours(1));
                statement.setBoolean(5, sessionRevoked);
                statement.setObject(6, LocalDateTime.now());
                statement.executeUpdate();
            }
        }
    }

    private void updateDeviceStatus(String status) throws Exception {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "UPDATE identidad_dispositivos SET estado = ? WHERE dispositivo_id = ?")) {
            statement.setString(1, status);
            statement.setObject(2, DEVICE_ID);
            statement.executeUpdate();
        }
    }

    private static String encoded(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public static class Profile implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of(
                    "realtime.admin.token", ADMIN_TOKEN,
                    "quarkus.http.test-port", "0",
                    "quarkus.datasource.jdbc.url", "jdbc:h2:mem:realtime-auth-endpoint;DB_CLOSE_DELAY=-1",
                    "quarkus.hibernate-orm.schema-management.strategy", "none");
        }
    }
}
