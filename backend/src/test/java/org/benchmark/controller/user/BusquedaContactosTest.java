package org.benchmark.controller.user;

import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;
import org.benchmark.auth.AuthService;
import org.benchmark.auth.UserAccount;
import org.benchmark.controller.login.AuthControllerSupport;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

class BusquedaContactosTest {
    @Test
    void requiresAnActiveMobileSession() {
        BusquedaContactos resource = resource(false);

        Response response = resource.search("contact@example.com", null);

        assertEquals(401, response.getStatus());
    }

    @Test
    void rejectsMalformedEmailBeforeQueryingUsers() {
        BusquedaContactos resource = resource(true);

        Response response = resource.search("not-an-email", null);

        assertEquals(400, response.getStatus());
    }

    private BusquedaContactos resource(boolean mobileSession) {
        BusquedaContactos resource = new BusquedaContactos();
        resource.auth = new AuthService() {
            @Override
            public boolean isMobileSession(String token) {
                return mobileSession;
            }

            @Override
            public Optional<UserAccount> currentUser(String token) {
                UserAccount user = new UserAccount();
                user.id = 1L;
                return Optional.of(user);
            }
        };
        resource.authSupport = new AuthControllerSupport() {
            @Override
            public String bearerToken(HttpHeaders headers) {
                return "test-session";
            }
        };
        return resource;
    }
}
