package org.benchmark.controller.login.appkotlin;

import jakarta.inject.Inject;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.core.Response;
import org.jboss.logging.Logger;
import org.benchmark.auth.AuthService;
import org.benchmark.auth.GoogleIdentityClient;
import org.benchmark.auth.GoogleOAuthConfigurationService;
import org.benchmark.auth.UserAccount;
import org.benchmark.controller.login.AuthControllerSupport;
import org.benchmark.controller.login.AuthRequests.GoogleMobileRequest;

import java.util.Map;

@Path("/api/mobile/auth")
public class MobileOAuth2Controller {
    private static final Logger LOG = Logger.getLogger(MobileOAuth2Controller.class);

    @Inject
    AuthService auth;

    @Inject
    GoogleIdentityClient googleClient;

    @Inject
    GoogleOAuthConfigurationService googleConfiguration;

    @Inject
    AuthControllerSupport support;

    @POST
    @Path("/google")
    public Response googleSignIn(GoogleMobileRequest request) {
        try {
            GoogleOAuthConfigurationService.RuntimeSettings settings =
                    googleConfiguration.getRuntimeSettings();
            if (!settings.enabled()) {
                return support.error(503, "El inicio de sesión con Google no está habilitado en este servidor.");
            }
            Map<String, Object> claims = googleClient.verifyIdToken(
                    request == null ? null : request.id_token(), settings.clientId());
            UserAccount user = auth.googleUser(claims);
            String token = auth.createMobileSession(user);
            return Response.ok(Map.of(
                    "success", true,
                    "message", "Login con Google exitoso",
                    "user", auth.userDto(user, false),
                    "token", token
            )).build();
        } catch (AuthService.AuthException e) {
            return support.error(e.status(), e.getMessage());
        } catch (Exception e) {
            LOG.error("Google mobile authentication failed", e);
            return support.error(500, "Error al autenticar con Google");
        }
    }

    @jakarta.ws.rs.GET
    @Path("/google/config")
    public Response googleConfig() {
        GoogleOAuthConfigurationService.RuntimeSettings settings =
                googleConfiguration.getRuntimeSettings();
        return Response.ok(Map.of(
                "enabled", settings.enabled(),
                "clientId", settings.enabled() ? settings.clientId() : ""))
                .header("Cache-Control", "no-store")
                .build();
    }
}
