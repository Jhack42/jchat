package org.benchmark.controller.login.appkotlin;

import jakarta.ws.rs.core.Response;
import org.benchmark.auth.AuthService;
import org.benchmark.controller.login.AuthControllerSupport;
import org.benchmark.controller.login.AuthRequests.EmailVerificationRequest;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MobileEmailVerificationControllerTest {
    @Test
    void verifiesTheTokenThroughTheMobilePostEndpoint() {
        MobileEmailVerificationController controller = new MobileEmailVerificationController();
        controller.auth = new AuthService() {
            @Override
            public boolean verifyEmail(String token) {
                assertEquals("one-time-token", token);
                return true;
            }
        };
        controller.support = new AuthControllerSupport();

        Response response = controller.verifyEmail(new EmailVerificationRequest("one-time-token"));

        @SuppressWarnings("unchecked")
        Map<String, Object> body = (Map<String, Object>) response.getEntity();
        assertEquals(200, response.getStatus());
        assertTrue((Boolean) body.get("success"));
    }
}
