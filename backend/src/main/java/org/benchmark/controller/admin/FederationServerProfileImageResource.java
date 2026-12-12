package org.benchmark.controller.admin;

import io.smallrye.common.annotation.Blocking;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.CacheControl;
import jakarta.ws.rs.core.Response;
import org.benchmark.identity.FederationServerProfileImageStore;

import java.util.Map;

@Path("/api/federation/v1/profile-image")
public class FederationServerProfileImageResource {
    @Inject
    FederationServerProfileImageStore images;

    @GET
    @Produces("image/png")
    @Blocking
    public Response get() {
        try {
            var image = images.read();
            if (image.isEmpty()) return Response.status(404).build();
            CacheControl cache = new CacheControl();
            cache.setMaxAge(300);
            return Response.ok(image.get())
                    .header("Cache-Control", cache)
                    .header("X-Content-Type-Options", "nosniff")
                    .header("Content-Disposition", "inline; filename=\"server-profile.png\"")
                    .build();
        } catch (FederationServerProfileImageStore.ImageException exception) {
            return Response.serverError()
                    .entity(Map.of("message", exception.getMessage()))
                    .type("application/json")
                    .build();
        }
    }
}
