package org.benchmark.auth;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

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
}
