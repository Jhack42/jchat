package org.benchmark.controller.admin;

import io.smallrye.common.annotation.Blocking;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.benchmark.auth.AuthService;
import org.benchmark.auth.GoogleOAuthConfigurationService;
import org.benchmark.auth.UserAccount;
import org.benchmark.controller.login.AuthControllerSupport;

import java.util.Map;
import java.util.Optional;

@Path("/api/admin/google-oauth")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
public class GoogleOAuthConfigurationResource {
    @Inject
    AuthService auth;

    @Inject
    AuthControllerSupport authSupport;

    @Inject
    GoogleOAuthConfigurationService googleOAuthConfiguration;

    public record UpdateRequest(String clientId, String clientSecret, boolean enabled) {
    }

    private record Authorization(UserAccount administrator, Response error) {
    }

    @GET
    @Blocking
    public Response get(@Context HttpHeaders headers) {
        Authorization authorization = authorize(headers);
        if (authorization.error() != null) return authorization.error();
        return Response.ok(Map.of("settings", googleOAuthConfiguration.getSettings()))
                .header("Cache-Control", "no-store")
                .build();
    }

    @PUT
    @Blocking
    public Response update(UpdateRequest request, @Context HttpHeaders headers) {
        Authorization authorization = authorize(headers);
        if (authorization.error() != null) return authorization.error();
        if (request == null) return authSupport.error(400, "Datos de configuración requeridos.");
        try {
            GoogleOAuthConfigurationService.SettingsView settings =
                    googleOAuthConfiguration.update(
                            new GoogleOAuthConfigurationService.Update(
                                    request.clientId(), request.clientSecret(), request.enabled()),
                            authorization.administrator().id);
            return Response.ok(Map.of(
                    "success", true,
                    "message", "Configuración de Google OAuth guardada.",
                    "settings", settings))
                    .header("Cache-Control", "no-store")
                    .build();
        } catch (IllegalArgumentException e) {
            return authSupport.error(400, e.getMessage());
        } catch (IllegalStateException e) {
            return authSupport.error(500,
                    "No se pudo proteger el Client Secret de Google. Verifica SMTP_CONFIG_ENCRYPTION_KEY.");
        }
    }

    private Authorization authorize(HttpHeaders headers) {
        Optional<UserAccount> current = auth.currentUser(authSupport.tokenFrom(headers));
        if (current.isEmpty()) {
            return new Authorization(null,
                    authSupport.error(401, "Debes iniciar sesión para administrar Google OAuth."));
        }
        if (!auth.isAdministrator(current.get().id)) {
            return new Authorization(null,
                    authSupport.error(403, "Solo un administrador puede configurar Google OAuth."));
        }
        return new Authorization(current.get(), null);
    }
}
