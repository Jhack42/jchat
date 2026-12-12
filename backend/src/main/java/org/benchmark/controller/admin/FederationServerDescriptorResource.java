package org.benchmark.controller.admin;

import io.smallrye.common.annotation.Blocking;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.benchmark.identity.FederationServerProfileService;

import java.util.Map;

@Path("/api/federation/v1/descriptor")
@Produces(MediaType.APPLICATION_JSON)
public class FederationServerDescriptorResource {
    @Inject
    FederationServerProfileService profiles;

    @GET
    @Blocking
    public Response get() {
        try {
            return Response.ok(profiles.publicDescriptor())
                    .header("Cache-Control", "no-store")
                    .build();
        } catch (FederationServerProfileService.ProfileException exception) {
            return Response.status(exception.status())
                    .entity(Map.of("success", false, "message", exception.getMessage()))
                    .header("Cache-Control", "no-store")
                    .build();
        } catch (IllegalStateException exception) {
            return Response.status(503)
                    .entity(Map.of("success", false, "message", exception.getMessage()))
                    .header("Cache-Control", "no-store")
                    .build();
        }
    }
}
