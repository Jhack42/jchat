package org.benchmark.controller.login.nextjs;

import jakarta.ws.rs.core.Response;
import org.benchmark.auth.AuthService;
import org.benchmark.auth.UserAccount;
import org.benchmark.controller.login.AuthControllerSupport;
import org.benchmark.controller.login.AuthRequests.RegisterRequest;
import org.benchmark.controller.login.AuthRequests.EmailVerificationRequest;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RegisterControllerTest {
    @Test
    void verifiesEmailByPostAfterExplicitConfirmation() {
        RegisterController controller = new RegisterController();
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

    @Test
    void marksNewAccountPendingWhenVerificationTokenIsCreated() {
        RegisterController controller = new RegisterController();
        controller.auth = new AuthService() {
            @Override
            public RegistrationResult register(String username, String email, String password,
                    boolean termsAccepted) {
                return new RegistrationResult(true, "Registro exitoso.", Map.of(), "verification-token");
            }

            @Override
            public UserAccount userByEmail(String email) {
                UserAccount user = new UserAccount();
                user.id = 2L;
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
            public String frontendOrigin(String requestedOrigin) {
                return requestedOrigin;
            }

            @Override
            public VerificationEmailResult sendVerification(
                    String email, String username, String token, boolean administrator,
                    String requestFrontendOrigin) {
                assertEquals("verification-token", token);
                return new VerificationEmailResult(true, "sent", "Correo enviado.");
            }
        };

        Response response = controller.register(
                new RegisterRequest("new-user", "user@example.com", "password", true),
                "http://localhost:3000", null);

        @SuppressWarnings("unchecked")
        Map<String, Object> body = (Map<String, Object>) response.getEntity();
        assertEquals(201, response.getStatus());
        assertEquals("verification_pending", body.get("accountStatus"));
        assertEquals("sent", body.get("emailStatus"));
    }

    @Test
    void createsVerifiedAccountWithoutSendingEmailWhenVerificationIsDisabled() {
        RegisterController controller = new RegisterController();
        controller.auth = new AuthService() {
            @Override
            public RegistrationResult register(String username, String email, String password,
                    boolean termsAccepted) {
                return new RegistrationResult(true,
                        "Registro exitoso. Ya puedes iniciar sesión.", Map.of(), null);
            }
        };
        controller.support = new AuthControllerSupport() {
            @Override
            public VerificationEmailResult sendVerification(
                    String email, String username, String token, boolean administrator,
                    String requestFrontendOrigin) {
                throw new AssertionError("No email should be sent when verification is disabled");
            }
        };

        Response response = controller.register(
                new RegisterRequest("first-admin", "admin@example.com", "password", true),
                null, null);

        @SuppressWarnings("unchecked")
        Map<String, Object> body = (Map<String, Object>) response.getEntity();
        assertEquals(201, response.getStatus());
        assertTrue((Boolean) body.get("success"));
        assertEquals("created", body.get("accountStatus"));
        assertEquals("Cuenta lista para iniciar sesión", body.get("notificationTitle"));
        assertFalse(body.containsKey("emailSent"));
    }

    @Test
    void identifiesExistingUnverifiedAccountAndResentVerificationEmail() {
        RegisterController controller = new RegisterController();
        controller.auth = new AuthService() {
            @Override
            public RegistrationResult register(String username, String email, String password,
                    boolean termsAccepted) {
                return new RegistrationResult(false,
                        "Correo de verificación reenviado. Por favor verifica tu correo electrónico.",
                        Map.of(), "verification-token");
            }

            @Override
            public UserAccount userByEmail(String email) {
                UserAccount user = new UserAccount();
                user.id = 1L;
                user.username = "existing-user";
                user.email = email;
                return user;
            }

            @Override
            public boolean isAdministrator(long userId) {
                return true;
            }
        };
        controller.support = new AuthControllerSupport() {
            @Override
            public String frontendOrigin(String requestedOrigin) {
                return requestedOrigin;
            }

            @Override
            public VerificationEmailResult sendVerification(
                    String email, String username, String token, boolean administrator,
                    String requestFrontendOrigin) {
                assertTrue(administrator);
                assertEquals("http://192.168.1.25:3001", requestFrontendOrigin);
                return new VerificationEmailResult(true, "sent",
                        "Correo de verificación reenviado a " + email + ".");
            }
        };

        Response response = controller.register(
                new RegisterRequest("existing-user", "user@example.com", "password", true),
                "http://192.168.1.25:3001", null);

        @SuppressWarnings("unchecked")
        Map<String, Object> body = (Map<String, Object>) response.getEntity();
        assertEquals(200, response.getStatus());
        assertTrue((Boolean) body.get("success"));
        assertEquals("verification_pending", body.get("accountStatus"));
        assertEquals("Correo de verificación enviado", body.get("notificationTitle"));
        assertEquals("sent", body.get("emailStatus"));
        assertTrue(((String) body.get("message")).contains("reenviado"));
    }
}
