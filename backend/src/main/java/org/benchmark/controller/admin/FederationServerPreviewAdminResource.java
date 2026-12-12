package org.benchmark.controller.admin;

import io.smallrye.common.annotation.Blocking;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.benchmark.auth.AuthService;
import org.benchmark.auth.UserAccount;
import org.benchmark.controller.login.AuthControllerSupport;
import org.benchmark.identity.FederationRemoteServerClient;

import java.util.Map;
import java.util.Optional;

@Path("/api/admin/federation/preview")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
public class FederationServerPreviewAdminResource {
    @Inject
    AuthService auth;

    @Inject
    AuthControllerSupport authSupport;

    @Inject
    FederationRemoteServerClient remoteServers;

    public record PreviewRequest(String origin) {
    }

    @POST
    @Blocking
    public Response preview(PreviewRequest request, @Context HttpHeaders headers) {
        Response authorizationError = authorize(headers);
        if (authorizationError != null) return authorizationError;
        if (request == null || request.origin() == null || request.origin().isBlank()) {
            return authSupport.error(400, "Indica el dominio o la dirección del servidor.");
        }
        try {
            FederationRemoteServerClient.RemoteServer remote = remoteServers.discover(request.origin());
            Object profile = remote.descriptor().get("profile");
            return Response.ok(Map.of(
                            "success", true,
                            "server", Map.of(
                                    "serverId", remote.serverId(),
                                    "origin", remote.origin().toString(),
                                    "profile", profile)))
                    .header("Cache-Control", "no-store")
                    .build();
        } catch (FederationRemoteServerClient.RemoteServerException exception) {
            return authSupport.error(exception.status(), exception.getMessage());
        }
    }

    private Response authorize(HttpHeaders headers) {
        Optional<UserAccount> current = auth.currentUser(authSupport.tokenFrom(headers));
        if (current.isEmpty()) {
            return authSupport.error(401, "Debes iniciar sesión para consultar servidores.");
        }
        if (!auth.isAdministrator(current.get().id)) {
            return authSupport.error(403, "Solo un administrador puede consultar servidores.");
        }
        return null;
    }
}
