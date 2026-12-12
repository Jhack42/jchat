package org.benchmark.controller.login;

import jakarta.ws.rs.core.Response;
import org.benchmark.auth.AuthService;
import org.benchmark.auth.EmailService;
import org.benchmark.auth.UserAccount;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuthControllerSupportTest {
    @Test
    void reportsAcceptedVerificationEmail() {
        AuthControllerSupport support = new AuthControllerSupport();
        support.emailService = new EmailService() {
            @Override
            public void sendVerification(
                    String email, String username, String token, boolean administrator, String requestFrontendOrigin) {
            }
        };

        AuthControllerSupport.VerificationEmailResult result =
                support.sendVerification("user@example.com", "user", "token", false, "http://localhost:3000");

        assertTrue(result.sent());
        assertEquals("sent", result.status());
        assertTrue(result.message().contains("user@example.com"));
    }

    @Test
    void marksSmtpExceptionAsUnconfirmedInsteadOfDefinitiveFailure() {
        AuthControllerSupport support = new AuthControllerSupport();
        support.emailService = new EmailService() {
            @Override
            public void sendVerification(
                    String email, String username, String token, boolean administrator, String requestFrontendOrigin) {
                throw new IllegalStateException("SMTP connection closed");
            }
        };

        AuthControllerSupport.VerificationEmailResult result =
                support.sendVerification("user@example.com", "user", "token", false, "http://localhost:3000");

        assertFalse(result.sent());
        assertEquals("unknown", result.status());
        assertTrue(result.message().contains("Puede haberse enviado"));
    }

    @Test
    void reportsIncompleteSmtpConfigurationAsFailure() {
        AuthControllerSupport support = new AuthControllerSupport();
        support.emailService = new EmailService() {
            @Override
            public void sendVerification(
                    String email, String username, String token, boolean administrator, String requestFrontendOrigin) {
                throw new EmailService.MailConfigurationException("Faltan variables SMTP");
            }
        };

        AuthControllerSupport.VerificationEmailResult result =
                support.sendVerification("user@example.com", "user", "token", false, "http://localhost:3000");

        assertFalse(result.sent());
        assertEquals("failed", result.status());
        assertEquals("Faltan variables SMTP", result.message());
    }

    @Test
    void acceptsPrivateClientAddressesAndTheirDynamicPortsForVerificationLinks() {
        AuthControllerSupport support = new AuthControllerSupport();
        support.frontendOrigins = "https://jchat.example.com";

        assertEquals("http://192.168.1.25:3001",
                support.frontendOrigin("http://192.168.1.25:3001"));
    }

    @Test
    void rejectsUnconfiguredPublicOriginsForVerificationLinks() {
        AuthControllerSupport support = new AuthControllerSupport();
        support.frontendOrigins = "https://jchat.example.com";

        assertEquals("https://jchat.example.com",
                support.frontendOrigin("https://attacker.example.org"));
    }

    @Test
    void allowsDifferentPortsOnAConfiguredPublicHost() {
        AuthControllerSupport support = new AuthControllerSupport();
        support.frontendOrigins = "https://jchat.example.com:3000";

        assertEquals("https://jchat.example.com:4000",
                support.frontendOrigin("https://jchat.example.com:4000"));
    }

    @Test
    void allowsRepeatedVerificationEmailResends() {
        AuthControllerSupport support = new AuthControllerSupport();
        support.frontendOrigins = "http://localhost:3000";
        AtomicInteger tokenCounter = new AtomicInteger();
        List<String> sentTokens = new java.util.ArrayList<>();
        support.auth = new AuthService() {
            @Override
            public String resendVerification(String email) {
                assertEquals("user@example.com", email);
                return "verification-token-" + tokenCounter.incrementAndGet();
            }

            @Override
            public UserAccount userByEmail(String email) {
                UserAccount user = new UserAccount();
                user.id = 1L;
                user.email = email;
                user.username = "user";
                return user;
            }

            @Override
            public boolean isAdministrator(long userId) {
                return false;
            }
        };
        support.emailService = new EmailService() {
            @Override
            public void sendVerification(
                    String email, String username, String token, boolean administrator, String requestFrontendOrigin) {
                sentTokens.add(token);
            }
        };

        Response first = support.resendVerification(
                Map.of("email", "user@example.com"), "http://localhost:3000");
        Response second = support.resendVerification(
                Map.of("email", "user@example.com"), "http://localhost:3000");

        assertEquals(200, first.getStatus());
        assertEquals(200, second.getStatus());
        assertEquals(List.of("verification-token-1", "verification-token-2"), sentTokens);
    }
}
