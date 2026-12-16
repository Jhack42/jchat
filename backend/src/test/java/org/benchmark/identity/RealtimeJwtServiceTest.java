package org.benchmark.identity;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RealtimeJwtServiceTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void startsWithoutRealtimeKeysWhenPathsAreNotConfigured() {
        RealtimeJwtService service = new RealtimeJwtService();
        service.privateKeyPath = "__not_configured__";
        service.publicKeyPath = "__not_configured__";

        assertDoesNotThrow(service::loadKeys);
        assertFalse(service.isConfigured());
    }

    @Test
    void ignoresAnIncompleteDefaultPairUntilBothFilesExist() {
        RealtimeJwtService service = new RealtimeJwtService();
        service.privateKeyPath = "__not_configured__";
        service.publicKeyPath = "__not_configured__";

        assertDoesNotThrow(service::loadKeys);
        assertFalse(service.isConfigured());
    }

    @Test
    void toleratesConfigurationWithOnlyOneKeyPath() {
        RealtimeJwtService service = new RealtimeJwtService();
        service.privateKeyPath = "private.pem";
        service.publicKeyPath = "__not_configured__";

        assertDoesNotThrow(service::loadKeys);
        assertEquals(RealtimeJwtService.KeyState.CONFIGURATION_ERROR,
                service.keyStatus().state());
    }

    @Test
    void generatesOneKeyPairAndRequiresRestartBeforeItIsActive() {
        RealtimeJwtService service = new RealtimeJwtService();
        service.privateKeyPath = temporaryDirectory.resolve("private.pem").toString();
        service.publicKeyPath = temporaryDirectory.resolve("public.pem").toString();
        service.keyId = "test-key";

        RealtimeJwtService.KeyStatus generated = service.generateKeyPair();

        assertEquals(RealtimeJwtService.KeyState.VALID, generated.state());
        assertFalse(generated.configured());
        assertFalse(generated.generationAllowed());
        assertTrue(generated.restartRequired());
        assertEquals("test-key", generated.keyId());
        assertTrue(Files.isRegularFile(temporaryDirectory.resolve("private.pem")));
        assertTrue(Files.isRegularFile(temporaryDirectory.resolve("public.pem")));

        RealtimeJwtService.KeyGenerationException duplicate = assertThrows(
                RealtimeJwtService.KeyGenerationException.class,
                service::generateKeyPair);
        assertEquals(409, duplicate.status());
    }

    @Test
    void reportsIncompleteAndMismatchedKeyPairsWithoutGeneratingAnything() throws Exception {
        Path privateKeyPath = temporaryDirectory.resolve("private.pem");
        Path publicKeyPath = temporaryDirectory.resolve("public.pem");

        RealtimeJwtService privateOnly = serviceWithPaths(privateKeyPath, publicKeyPath);
        Files.writeString(privateKeyPath, pem("PRIVATE KEY", generatedKeyPair().getPrivate().getEncoded()));
        assertEquals(RealtimeJwtService.KeyState.PRIVATE_ONLY,
                privateOnly.keyStatus().state());
        assertFalse(privateOnly.keyStatus().generationAllowed());

        Files.delete(privateKeyPath);
        Files.writeString(publicKeyPath, pem("PUBLIC KEY", generatedKeyPair().getPublic().getEncoded()));
        RealtimeJwtService publicOnly = serviceWithPaths(privateKeyPath, publicKeyPath);
        assertEquals(RealtimeJwtService.KeyState.PUBLIC_ONLY,
                publicOnly.keyStatus().state());
        assertFalse(publicOnly.keyStatus().generationAllowed());

        KeyPair first = generatedKeyPair();
        KeyPair second = generatedKeyPair();
        Files.writeString(privateKeyPath, pem("PRIVATE KEY", first.getPrivate().getEncoded()));
        Files.writeString(publicKeyPath, pem("PUBLIC KEY", second.getPublic().getEncoded()));
        RealtimeJwtService mismatch = serviceWithPaths(privateKeyPath, publicKeyPath);
        assertEquals(RealtimeJwtService.KeyState.MISMATCH, mismatch.keyStatus().state());
        assertFalse(mismatch.keyStatus().generationAllowed());
    }

    @Test
    void reportsAValidExistingPairAsPendingRestart() throws Exception {
        KeyPair keyPair = generatedKeyPair();
        Path privateKeyPath = temporaryDirectory.resolve("private.pem");
        Path publicKeyPath = temporaryDirectory.resolve("public.pem");
        Files.writeString(privateKeyPath, pem("PRIVATE KEY", keyPair.getPrivate().getEncoded()));
        Files.writeString(publicKeyPath, pem("PUBLIC KEY", keyPair.getPublic().getEncoded()));

        RealtimeJwtService service = serviceWithPaths(privateKeyPath, publicKeyPath);
        RealtimeJwtService.KeyStatus status = service.keyStatus();

        assertEquals(RealtimeJwtService.KeyState.VALID, status.state());
        assertFalse(status.configured());
        assertFalse(status.generationAllowed());
        assertTrue(status.restartRequired());
    }

    @Test
    void reportsInvalidKeyFilesAndUnsafePaths() throws Exception {
        Path privateKeyPath = temporaryDirectory.resolve("private.pem");
        Path publicKeyPath = temporaryDirectory.resolve("public.pem");
        KeyPair keyPair = generatedKeyPair();

        Files.writeString(privateKeyPath, "invalid private key");
        Files.writeString(publicKeyPath, pem("PUBLIC KEY", keyPair.getPublic().getEncoded()));
        RealtimeJwtService invalidPrivate = serviceWithPaths(privateKeyPath, publicKeyPath);
        assertEquals(RealtimeJwtService.KeyState.INVALID_PRIVATE,
                invalidPrivate.keyStatus().state());

        Files.writeString(privateKeyPath, pem("PRIVATE KEY", keyPair.getPrivate().getEncoded()));
        Files.writeString(publicKeyPath, "invalid public key");
        RealtimeJwtService invalidPublic = serviceWithPaths(privateKeyPath, publicKeyPath);
        assertEquals(RealtimeJwtService.KeyState.INVALID_PUBLIC,
                invalidPublic.keyStatus().state());

        Files.delete(publicKeyPath);
        Files.createDirectory(publicKeyPath);
        RealtimeJwtService unsafePath = serviceWithPaths(privateKeyPath, publicKeyPath);
        assertEquals(RealtimeJwtService.KeyState.ACCESS_ERROR,
                unsafePath.keyStatus().state());
    }

    @Test
    void loadsGeneratedKeyPairAfterRestart() throws Exception {
        RealtimeJwtService service = new RealtimeJwtService();
        service.privateKeyPath = temporaryDirectory.resolve("private.pem").toString();
        service.publicKeyPath = temporaryDirectory.resolve("public.pem").toString();
        service.keyId = "test-key";
        service.generateKeyPair();

        RealtimeJwtService restarted = new RealtimeJwtService();
        restarted.objectMapper = new ObjectMapper();
        restarted.privateKeyPath = service.privateKeyPath;
        restarted.publicKeyPath = service.publicKeyPath;
        restarted.keyId = "test-key";
        restarted.loadKeys();

        assertTrue(restarted.isConfigured());
        assertFalse(restarted.keyStatus().restartRequired());
    }

    @Test
    void signsTheMetadataRustNeedsToAttributeConnections() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair keyPair = generator.generateKeyPair();
        Path privateKeyPath = temporaryDirectory.resolve("private.pem");
        Path publicKeyPath = temporaryDirectory.resolve("public.pem");
        Files.writeString(privateKeyPath, pem("PRIVATE KEY", keyPair.getPrivate().getEncoded()));
        Files.writeString(publicKeyPath, pem("PUBLIC KEY", keyPair.getPublic().getEncoded()));

        RealtimeJwtService service = new RealtimeJwtService();
        service.objectMapper = new ObjectMapper();
        service.privateKeyPath = privateKeyPath.toString();
        service.publicKeyPath = publicKeyPath.toString();
        service.issuer = "test-issuer";
        service.keyId = "test-key";
        service.loadKeys();

        UUID identityId = UUID.randomUUID();
        UUID deviceId = UUID.randomUUID();
        var issued = service.issue(
                identityId,
                deviceId,
                42L,
                "alice",
                "jchat:identity:v1:ed25519-sha256:" + "A".repeat(43),
                new byte[32],
                "Android phone",
                "ANDROID",
                "auth-session-1",
                List.of("ROLE_USER"));
        String encodedClaims = issued.token().split("\\.")[1];
        Map<String, Object> claims = service.objectMapper.readValue(
                Base64.getUrlDecoder().decode(encodedClaims),
                new TypeReference<>() {});

        assertEquals(identityId.toString(), claims.get("sub"));
        assertEquals(deviceId.toString(), claims.get("device_id"));
        assertEquals("42", claims.get("user_id"));
        assertEquals("alice", claims.get("username"));
        assertEquals("jchat:identity:v1:ed25519-sha256:" + "A".repeat(43), claims.get("identity_ref"));
        assertEquals(Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]),
                claims.get("device_signing_public_key"));
        assertTrue(((List<?>) claims.get("permissions")).contains("realtime:profile"));
        assertEquals("Android phone", claims.get("device_name"));
        assertEquals("ANDROID", claims.get("platform"));
        assertEquals("auth-session-1", claims.get("session_id"));
        assertNotNull(claims.get("jti"));
    }

    private static String pem(String label, byte[] encoded) {
        return "-----BEGIN " + label + "-----\n"
                + Base64.getMimeEncoder(64, new byte[] {'\n'}).encodeToString(encoded)
                + "\n-----END " + label + "-----\n";
    }

    private RealtimeJwtService serviceWithPaths(Path privateKeyPath, Path publicKeyPath) {
        RealtimeJwtService service = new RealtimeJwtService();
        service.privateKeyPath = privateKeyPath.toString();
        service.publicKeyPath = publicKeyPath.toString();
        service.keyId = "test-key";
        return service;
    }

    private static KeyPair generatedKeyPair() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        return generator.generateKeyPair();
    }
}
