package org.benchmark.identity;

import jakarta.inject.Inject;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.benchmark.auth.AuthService;
import org.benchmark.auth.AuthSession;
import org.benchmark.auth.UserAccount;
import org.benchmark.controller.login.AuthControllerSupport;

@Path("/api/mobile/push")
@Produces(MediaType.APPLICATION_JSON)
public class PushEndpointResource {
    @Inject
    AuthService auth;

    @Inject
    AuthControllerSupport authSupport;

    @Inject
    PushEndpointService endpoints;

    @POST
    @Path("/register")
    public Response register(@Context HttpHeaders headers, RegisterRequest request) {
        AuthContext context = authenticated(headers);
        if (request == null || request.token() == null || request.token().isBlank()) {
            return Response.status(400).entity("{\"message\":\"Token FCM requerido.\"}")
                    .type(MediaType.APPLICATION_JSON).build();
        }
        try {
            endpoints.register(context.user(), context.session(), request.token());
            return Response.noContent().build();
        } catch (IllegalArgumentException exception) {
            return Response.status(400).entity("{\"message\":\"" + exception.getMessage() + "\"}")
                    .type(MediaType.APPLICATION_JSON).build();
        }
    }

    @DELETE
    @Path("/register")
    public Response revoke(@Context HttpHeaders headers) {
        AuthContext context = authenticated(headers);
        endpoints.revoke(context.user(), context.session());
        return Response.noContent().build();
    }

    private AuthContext authenticated(HttpHeaders headers) {
        String token = authSupport.tokenFrom(headers);
        UserAccount user = auth.currentUser(token)
                .orElseThrow(() -> new jakarta.ws.rs.WebApplicationException(
                        "Autenticación requerida", 401));
        AuthSession session = auth.currentSession(token)
                .orElseThrow(() -> new jakarta.ws.rs.WebApplicationException(
                        "Sesión requerida", 401));
        return new AuthContext(user, session);
    }

    public record RegisterRequest(String token) {
    }

    private record AuthContext(UserAccount user, AuthSession session) {
    }
}
