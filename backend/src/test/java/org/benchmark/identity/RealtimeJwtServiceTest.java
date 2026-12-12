package org.benchmark.identity;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class RealtimeJwtServiceTest {
    @Test
    void startsWithoutRealtimeKeysWhenPathsAreNotConfigured() {
        RealtimeJwtService service = new RealtimeJwtService();
        service.privateKeyPath = "__not_configured__";
        service.publicKeyPath = "__not_configured__";

        assertDoesNotThrow(service::loadKeys);
        assertFalse(service.isConfigured());
    }

    @Test
    void rejectsConfigurationWithOnlyOneKeyPath() {
        RealtimeJwtService service = new RealtimeJwtService();
        service.privateKeyPath = "private.pem";
        service.publicKeyPath = "__not_configured__";

        assertThrows(IllegalStateException.class, service::loadKeys);
    }
}
