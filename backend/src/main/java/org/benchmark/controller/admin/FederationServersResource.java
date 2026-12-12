package org.benchmark.controller.admin;

import io.smallrye.common.annotation.Blocking;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.benchmark.auth.AuthService;
import org.benchmark.auth.UserAccount;
import org.benchmark.controller.login.AuthControllerSupport;
import org.benchmark.identity.FederationDirectoryService;

import java.util.Map;
import java.util.Optional;

@Path("/api/admin/federation/servers")
@Produces(MediaType.APPLICATION_JSON)
public class FederationServersResource {
    @Inject
    AuthService auth;

    @Inject
    AuthControllerSupport authSupport;

    @Inject
    FederationDirectoryService federationDirectory;

    private record Authorization(UserAccount administrator, Response error) {
    }

    @GET
    @Blocking
    public Response list(@Context HttpHeaders headers) {
        Authorization authorization = authorize(headers);
        if (authorization.error() != null) return authorization.error();

        return Response.ok(Map.of("servers", federationDirectory.listKnownServers()))
                .header("Cache-Control", "no-store")
                .build();
    }

    private Authorization authorize(HttpHeaders headers) {
        Optional<UserAccount> current = auth.currentUser(authSupport.tokenFrom(headers));
        if (current.isEmpty()) {
            return new Authorization(null,
                    authSupport.error(401, "Debes iniciar sesión para ver los servidores federados."));
        }
        if (!auth.isAdministrator(current.get().id)) {
            return new Authorization(null,
                    authSupport.error(403, "Solo un administrador puede ver los servidores federados."));
        }
        return new Authorization(current.get(), null);
    }
}
