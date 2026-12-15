package org.benchmark.controller.admin;

import io.smallrye.common.annotation.Blocking;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.PATCH;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.benchmark.auth.AuthService;
import org.benchmark.auth.UserAccount;
import org.benchmark.controller.login.AuthControllerSupport;

import java.util.Map;
import java.util.Optional;

@Path("/api/admin/users")
@Produces(MediaType.APPLICATION_JSON)
public class AdminUsersResource {
    @Inject
    AuthService auth;

    @Inject
    AuthControllerSupport authSupport;

    private record Authorization(UserAccount administrator, Response error) {
    }

    public record RoleUpdateRequest(String role) {
    }

    @GET
    @Blocking
    public Response list(@Context HttpHeaders headers) {
        Authorization authorization = authorize(headers);
        if (authorization.error() != null) return authorization.error();

        return Response.ok(Map.of(
                        "users",
                        auth.administratorUsers(authorization.administrator().id)))
                .header("Cache-Control", "no-store")
                .build();
    }

    @DELETE
    @Path("/{userId}")
    @Blocking
    public Response delete(@PathParam("userId") long userId, @Context HttpHeaders headers) {
        Authorization authorization = authorize(headers);
        if (authorization.error() != null) return authorization.error();

        try {
            if (!auth.deleteRegisteredUser(authorization.administrator().id, userId)) {
                return authSupport.error(404, "Usuario no encontrado.");
            }
            return Response.ok(Map.of(
                            "success", true,
                            "message", "Usuario eliminado."))
                    .header("Cache-Control", "no-store")
                    .build();
        } catch (AuthService.AuthException e) {
            return authSupport.error(e.status(), e.getMessage());
        }
    }

    @DELETE
    @Path("/{userId}/identity")
    @Blocking
    public Response deleteIdentity(
            @PathParam("userId") long userId,
            @Context HttpHeaders headers) {
        Authorization authorization = authorize(headers);
        if (authorization.error() != null) return authorization.error();

        if (!auth.deleteUserIdentity(userId)) {
            return authSupport.error(404, "El usuario no tiene una identidad vinculada.");
        }
        return Response.ok(Map.of(
                        "success", true,
                        "message", "Identidad eliminada.",
                        "users", auth.administratorUsers(authorization.administrator().id)))
                .header("Cache-Control", "no-store")
                .build();
    }

    @PATCH
    @Path("/{userId}/role")
    @Consumes(MediaType.APPLICATION_JSON)
    @Blocking
    public Response updateRole(
            @PathParam("userId") long userId,
            RoleUpdateRequest request,
            @Context HttpHeaders headers) {
        Authorization authorization = authorize(headers);
        if (authorization.error() != null) return authorization.error();
        if (request == null
                || (!"ROLE_ADMIN".equals(request.role()) && !"ROLE_USER".equals(request.role()))) {
            return authSupport.error(400, "El rol debe ser ROLE_ADMIN o ROLE_USER.");
        }

        try {
            if (!auth.changeRegisteredUserRole(
                    authorization.administrator().id,
                    userId,
                    request.role())) {
                return authSupport.error(404, "Usuario no encontrado.");
            }
            return Response.ok(Map.of(
                            "success", true,
                            "message", "Rol de usuario actualizado.",
                            "users", auth.administratorUsers(authorization.administrator().id)))
                    .header("Cache-Control", "no-store")
                    .build();
        } catch (AuthService.AuthException e) {
            return authSupport.error(e.status(), e.getMessage());
        }
    }

    private Authorization authorize(HttpHeaders headers) {
        Optional<UserAccount> current = auth.currentUser(authSupport.tokenFrom(headers));
        if (current.isEmpty()) {
            return new Authorization(null,
                    authSupport.error(401, "Debes iniciar sesión para administrar usuarios."));
        }
        if (!auth.isAdministrator(current.get().id)) {
            return new Authorization(null,
                    authSupport.error(403, "Solo un administrador puede administrar usuarios."));
        }
        return new Authorization(current.get(), null);
    }
}
