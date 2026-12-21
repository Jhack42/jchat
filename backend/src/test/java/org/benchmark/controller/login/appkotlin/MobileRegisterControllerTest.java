package org.benchmark.controller.login.appkotlin;

import jakarta.ws.rs.core.Response;
import org.benchmark.auth.AuthService;
import org.benchmark.controller.login.AuthControllerSupport;
import org.benchmark.controller.login.AuthRequests.RegisterRequest;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
        controller.support = new AuthControllerSupport() {
            @Override
            public String trustedFrontendOrigin(String requestedOrigin) {
                return requestedOrigin;
            }
        };

        Response response = controller.register(
                new RegisterRequest("ab", "user@example.com", "password", true),
                "https://chat.example.com",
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

    @Test
    void usesTheAppServerOriginForTheVerificationEmail() {
        MobileRegisterController controller = new MobileRegisterController();
        controller.auth = new AuthService() {
            @Override
            public RegistrationResult register(
                    String username, String email, String password, boolean termsAccepted) {
                return new RegistrationResult(true, "Registro exitoso.", Map.of(), "verify-token");
            }

            @Override
            public org.benchmark.auth.UserAccount userByEmail(String email) {
                org.benchmark.auth.UserAccount user = new org.benchmark.auth.UserAccount();
                user.id = 7L;
                user.username = "new-user";
                user.email = email;
                return user;
            }

            @Override
            public boolean isAdministrator(long userId) {
                return false;
            }
        };
        controller.support = new AuthControllerSupport() {
            @Override
            public String trustedFrontendOrigin(String requestedOrigin) {
                return requestedOrigin;
            }

            @Override
            public VerificationEmailResult sendVerification(
                    String email, String username, String token, boolean administrator,
                    String requestFrontendOrigin) {
                assertEquals("https://chat.example.com", requestFrontendOrigin);
                assertEquals("verify-token", token);
                return new VerificationEmailResult(true, "sent", "Correo enviado.");
            }
        };

        Response response = controller.register(
                new RegisterRequest("new-user", "user@example.com", "password", true),
                "https://chat.example.com",
                null);

        @SuppressWarnings("unchecked")
        Map<String, Object> body = (Map<String, Object>) response.getEntity();
        assertEquals(201, response.getStatus());
        assertEquals("verification_pending", body.get("accountStatus"));
        assertTrue((Boolean) body.get("emailSent"));
    }

    @Test
    void rejectsAnUntrustedAppOriginBeforeCreatingTheAccount() {
        MobileRegisterController controller = new MobileRegisterController();
        controller.auth = new AuthService() {
            @Override
            public RegistrationResult register(
                    String username, String email, String password, boolean termsAccepted) {
                throw new AssertionError("Registration must not run for an untrusted origin");
            }
        };
        controller.support = new AuthControllerSupport() {
            @Override
            public String trustedFrontendOrigin(String requestedOrigin) {
                return null;
            }
        };

        Response response = controller.register(
                new RegisterRequest("new-user", "user@example.com", "password", true),
                "https://attacker.example",
                null);

        assertEquals(400, response.getStatus());
        @SuppressWarnings("unchecked")
        Map<String, Object> body = (Map<String, Object>) response.getEntity();
        assertTrue(((String) body.get("message")).contains("AUTH_FRONTEND_ORIGIN"));
    }
}
