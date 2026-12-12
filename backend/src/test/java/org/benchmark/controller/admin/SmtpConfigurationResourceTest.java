package org.benchmark.controller.admin;

import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;
import org.benchmark.auth.AuthService;
import org.benchmark.auth.SmtpConfigurationService;
import org.benchmark.auth.UserAccount;
import org.benchmark.controller.login.AuthControllerSupport;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SmtpConfigurationResourceTest {
    @Test
    void deniesSmtpSettingsToNonAdministrators() {
        SmtpConfigurationResource resource = new SmtpConfigurationResource();
        resource.auth = new AuthService() {
            @Override
            public Optional<UserAccount> currentUser(String token) {
                UserAccount user = new UserAccount();
                user.id = 1L;
                return Optional.of(user);
            }

            @Override
            public boolean isAdministrator(long userId) {
                return false;
            }
        };
        resource.authSupport = new AuthControllerSupport() {
            @Override
            public String tokenFrom(HttpHeaders headers) {
                return "test-session";
            }
        };
        resource.smtpConfiguration = new SmtpConfigurationService() {
            @Override
            public SettingsView getSettings() {
                throw new AssertionError("SMTP settings must not be read for non-admins");
            }
        };

        Response response = resource.get(null);

        assertEquals(403, response.getStatus());
    }
}
