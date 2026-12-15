package org.benchmark.identity;

import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.WebApplicationException;
import org.benchmark.auth.AuthService;
import org.benchmark.controller.login.AuthControllerSupport;

@Path("/api/realtime")
@Produces(MediaType.APPLICATION_JSON)
public class RealtimeMessagePolicyResource {
    @Inject
    AuthService auth;

    @Inject
    AuthControllerSupport authSupport;

    @Inject
    RealtimeMessagePolicy policy;

    @GET
    @Path("/message-policy")
    public RealtimeMessagePolicy.Response messagePolicy(@Context HttpHeaders headers) {
        auth.currentUser(authSupport.tokenFrom(headers))
                .orElseThrow(() -> new WebApplicationException(
                        "Autenticación requerida",
                        401));
        return policy.response();
    }
}
