package org.benchmark.auth;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuthTokenServiceTest {
    @Test
    void persistsDevelopmentSecretAcrossLoads(@TempDir Path temporaryDirectory) throws Exception {
        Path secretFile = temporaryDirectory.resolve("auth-jwt.secret");

        String generated = AuthTokenService.loadOrCreateDevelopmentSecret(secretFile);

        assertTrue(Files.isRegularFile(secretFile));
        assertTrue(generated.length() >= 32);
        assertEquals(generated, AuthTokenService.loadOrCreateDevelopmentSecret(secretFile));
    }

    @Test
    void reportsMissingExpiredAndInvalidTokensWithoutExposingTokenContents() throws Exception {
        String secret = "local-test-signing-secret-that-is-long-enough";
        AuthTokenService service = tokenService(secret);

        assertEquals("token_missing", service.verifyDetailed(null).failureReason());
        assertEquals("token_invalid", service.verifyDetailed("not-a-jwt").failureReason());

        String expired = signedToken(service, secret, Map.of(
                "iss", "test-issuer",
                "exp", Instant.now().minusSeconds(1).getEpochSecond()));
        assertEquals("token_expired", service.verifyDetailed(expired).failureReason());

        String valid = signedToken(service, secret, Map.of(
                "iss", "test-issuer",
                "exp", Instant.now().plusSeconds(120).getEpochSecond()));
        assertTrue(service.verifyDetailed(valid).verified());

        int signatureIndex = valid.lastIndexOf('.') + 1;
        char replacement = valid.charAt(signatureIndex) == 'A' ? 'B' : 'A';
        String invalidSignature = valid.substring(0, signatureIndex)
                + replacement
                + valid.substring(signatureIndex + 1);
        assertEquals("token_invalid", service.verifyDetailed(invalidSignature).failureReason());
    }

    private static AuthTokenService tokenService(String secret) throws Exception {
        AuthTokenService service = new AuthTokenService();
        service.objectMapper = JsonMapper.builder().build();
        service.issuer = "test-issuer";
        service.legacyHmacEnabled = true;
        Field secretField = AuthTokenService.class.getDeclaredField("secret");
        secretField.setAccessible(true);
        secretField.set(service, secret);
        return service;
    }

    private static String signedToken(
            AuthTokenService service,
            String secret,
            Map<String, Object> claims
    ) throws Exception {
        Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
        String header = encoder.encodeToString(service.objectMapper.writeValueAsBytes(
                Map.of("alg", "HS256", "typ", "JWT")));
        String payload = encoder.encodeToString(service.objectMapper.writeValueAsBytes(claims));
        String unsigned = header + "." + payload;
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return unsigned + "." + encoder.encodeToString(mac.doFinal(unsigned.getBytes(StandardCharsets.US_ASCII)));
    }
}
