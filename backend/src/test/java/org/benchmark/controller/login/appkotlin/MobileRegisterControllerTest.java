package org.benchmark.controller.login.appkotlin;

import jakarta.ws.rs.core.Response;
import org.benchmark.auth.AuthService;
import org.benchmark.controller.login.AuthControllerSupport;
import org.benchmark.controller.login.AuthRequests.RegisterRequest;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class MobileRegisterControllerTest {
    @Test
    void returnsSpecificServerValidationMessagesForMobileRegistration() {
        MobileRegisterController controller = new MobileRegisterController();
        controller.auth = new AuthService() {
            @Override
            public RegistrationResult register(
                    String username, String email, String password, boolean termsAccepted) {
                return new RegistrationResult(
                        false,
                        "Datos de registro inválidos",
                        Map.of("username", "El nombre de usuario debe tener al menos 3 caracteres"),
                        null);
            }
        };
        controller.support = new AuthControllerSupport();

        Response response = controller.register(
                new RegisterRequest("ab", "user@example.com", "password", true),
                null);

        @SuppressWarnings("unchecked")
        Map<String, Object> body = (Map<String, Object>) response.getEntity();
        assertEquals(400, response.getStatus());
        assertFalse((Boolean) body.get("success"));
        assertEquals(
                "El nombre de usuario debe tener al menos 3 caracteres",
                body.get("message"));
        @SuppressWarnings("unchecked")
        Map<String, String> errors = (Map<String, String>) body.get("errors");
        assertEquals(body.get("message"), errors.get("username"));
    }
}
