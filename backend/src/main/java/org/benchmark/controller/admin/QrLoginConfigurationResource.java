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
import org.benchmark.auth.QrLoginConfigurationService;
import org.benchmark.auth.UserAccount;
import org.benchmark.controller.login.AuthControllerSupport;

import java.util.Map;
import java.util.Optional;

@Path("/api/admin/qr-login")
@Produces(MediaType.APPLICATION_JSON)
public class QrLoginConfigurationResource {
    @Inject
    AuthService auth;

    @Inject
    AuthControllerSupport authSupport;

    @Inject
    QrLoginConfigurationService qrLoginConfiguration;

    public record UpdateRequest(boolean enabled) {
    }

    private record Authorization(UserAccount administrator, Response error) {
    }

    @GET
    @Blocking
    public Response get(@Context HttpHeaders headers) {
        Authorization authorization = authorize(headers);
        if (authorization.error() != null) return authorization.error();
        return Response.ok(Map.of("settings", qrLoginConfiguration.getSettings()))
                .header("Cache-Control", "no-store")
                .build();
    }

    @PUT
    @Consumes(MediaType.APPLICATION_JSON)
    @Blocking
    public Response update(UpdateRequest request, @Context HttpHeaders headers) {
        Authorization authorization = authorize(headers);
        if (authorization.error() != null) return authorization.error();
        if (request == null) return authSupport.error(400, "Indica si el acceso por QR estará habilitado.");

        QrLoginConfigurationService.SettingsView settings =
                qrLoginConfiguration.update(request.enabled(), authorization.administrator().id);
        return Response.ok(Map.of(
                        "success", true,
                        "message", "Configuración del acceso por QR guardada.",
                        "settings", settings))
                .header("Cache-Control", "no-store")
                .build();
    }

    private Authorization authorize(HttpHeaders headers) {
        Optional<UserAccount> current = auth.currentUser(authSupport.tokenFrom(headers));
        if (current.isEmpty()) {
            return new Authorization(null,
                    authSupport.error(401, "Debes iniciar sesión para administrar el acceso por QR."));
        }
        if (!auth.isAdministrator(current.get().id)) {
            return new Authorization(null,
                    authSupport.error(403, "Solo un administrador puede configurar el acceso por QR."));
        }
        return new Authorization(current.get(), null);
    }
}
