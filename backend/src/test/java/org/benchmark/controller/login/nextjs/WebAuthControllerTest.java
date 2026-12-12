package org.benchmark.controller.login.nextjs;

import jakarta.ws.rs.core.Response;
import org.benchmark.auth.AuthService;
import org.benchmark.controller.login.AuthControllerSupport;
import org.benchmark.controller.login.AuthRequests.LoginRequest;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class WebAuthControllerTest {
    @Test
    void returnsTheBackendCauseAsJsonWhenLoginFailsUnexpectedly() {
        WebAuthController controller = new WebAuthController();
        controller.auth = new AuthService() {
            @Override
            public LoginResult loginWeb(String email, String password) {
                throw new IllegalStateException("Login failed", new IllegalStateException("database table missing"));
            }
        };
        controller.support = new AuthControllerSupport();

        Response response = controller.login(new LoginRequest(
                "user@example.com", "password", false, null, null, null));

        @SuppressWarnings("unchecked")
        Map<String, Object> body = (Map<String, Object>) response.getEntity();
        assertEquals(500, response.getStatus());
        assertEquals(false, body.get("success"));
        assertEquals("database table missing", body.get("message"));
    }
}
