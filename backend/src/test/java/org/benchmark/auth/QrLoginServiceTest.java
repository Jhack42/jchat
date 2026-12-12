package org.benchmark.auth;

import jakarta.ws.rs.WebApplicationException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class QrLoginServiceTest {
    @Test
    void doesNotStartQrLoginUntilEnabled() {
        QrLoginService service = new QrLoginService();
        service.qrLoginConfiguration = new QrLoginConfigurationService() {
            @Override
            public boolean isEnabled() {
                return false;
            }
        };

        WebApplicationException exception =
                assertThrows(WebApplicationException.class, () -> service.start("Browser"));

        assertEquals(404, exception.getResponse().getStatus());
    }
}
