package org.benchmark.identity;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FederationServerSigningServiceTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void createsAndKeepsAStablePrivateKeyForTheServerIdentity() throws Exception {
        FederationServerSigningService service = service();
        String serverId = UUID.randomUUID().toString();
        Path privateKeyPath = temporaryDirectory.resolve("signing-key.pem");

        FederationServerSigningService.PreparedIdentity identity = service.prepareLocalIdentity(serverId);

        assertEquals(identity.keyId(), UUID.fromString(identity.keyId()).toString());
        assertFalse(Files.exists(privateKeyPath));
        service.activateGeneratedPrivateKey(identity.stagedPrivateKey());

        assertTrue(service.configuredPrivateKeyMatches(serverId, identity.publicKey()));
        assertArrayEquals(IdentityCrypto.sha256(identity.publicKey()), identity.fingerprint());
        assertThrows(IllegalStateException.class, () -> service.prepareLocalIdentity(serverId));
        assertTrue(Files.readString(privateKeyPath).contains("BEGIN PRIVATE KEY"));
    }

    @Test
    void refusesToOverwriteAnExistingSigningKey() throws Exception {
        FederationServerSigningService service = service();
        Path privateKeyPath = temporaryDirectory.resolve("signing-key.pem");
        Files.writeString(privateKeyPath, "existing private key");

        IllegalStateException exception = assertThrows(
                IllegalStateException.class,
                () -> service.prepareLocalIdentity(UUID.randomUUID().toString()));

        assertEquals(
                "Ya existe un archivo de firma; no se sobrescribió para proteger la identidad.",
                exception.getMessage());
        assertEquals("existing private key", Files.readString(privateKeyPath));
    }

    private FederationServerSigningService service() {
        FederationServerSigningService service = new FederationServerSigningService();
        service.privateKeyPath = temporaryDirectory.resolve("signing-key.pem").toString();
        return service;
    }
}
