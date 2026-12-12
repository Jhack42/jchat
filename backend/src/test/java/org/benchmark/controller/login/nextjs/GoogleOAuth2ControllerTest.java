package org.benchmark.controller.login.nextjs;

import jakarta.ws.rs.core.Response;
import org.benchmark.auth.GoogleOAuthConfigurationService;
import org.benchmark.controller.login.AuthControllerSupport;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class GoogleOAuth2ControllerTest {
    @Test
    void createsOidcRedirectForAllowedFrontendCallback() {
        GoogleOAuth2Controller controller = new GoogleOAuth2Controller();
        controller.frontendOrigins = "http://localhost:3000";
        controller.support = new AuthControllerSupport();
        controller.googleConfiguration = new GoogleOAuthConfigurationService() {
            @Override
            public SettingsView getSettings() {
                return new SettingsView("test-client-id", true, true, "database", null);
            }
        };

        Response response = controller.getGoogleAuthUrl("http://localhost:3000");

        assertEquals(200, response.getStatus());
        Map<?, ?> body = (Map<?, ?>) response.getEntity();
        Map<String, String> query = Arrays.stream(URI.create((String) body.get("redirect_url"))
                        .getRawQuery().split("&"))
                .map(part -> part.split("=", 2))
                .collect(Collectors.toMap(
                        parts -> URLDecoder.decode(parts[0], StandardCharsets.UTF_8),
                        parts -> URLDecoder.decode(parts[1], StandardCharsets.UTF_8)));

        assertEquals(
                "http://localhost:3000/api/auth/google/callback",
                query.get("redirect_uri"));
        assertEquals("openid email profile", query.get("scope"));
        assertFalse(query.get("state").isBlank());
        assertFalse(query.get("nonce").isBlank());
        assertEquals(3, response.getStringHeaders().get("Set-Cookie").size());
    }

    @Test
    void refusesGoogleRedirectWhenAdministratorDisabledLogin() {
        GoogleOAuth2Controller controller = new GoogleOAuth2Controller();
        controller.frontendOrigins = "http://localhost:3000";
        controller.support = new AuthControllerSupport();
        controller.googleConfiguration = new GoogleOAuthConfigurationService() {
            @Override
            public SettingsView getSettings() {
                return new SettingsView("test-client-id", false, true, "database", null);
            }
        };

        Response response = controller.getGoogleAuthUrl("http://localhost:3000");

        assertEquals(503, response.getStatus());
    }
}
