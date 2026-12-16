package org.benchmark.controller.publicapi;

import io.smallrye.common.annotation.Blocking;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.benchmark.identity.FederationServerProfileImageStore;
import org.benchmark.identity.FederationServerProfileService;

import java.util.Map;
import java.util.Optional;

@Path("/api/public/server-profile")
@Produces(MediaType.APPLICATION_JSON)
public class PublicServerProfileResource {
    @Inject
    FederationServerProfileService profiles;

    @GET
    @Blocking
    public Response getProfile() {
        try {
            return Response.ok(Map.of("profile", profiles.publicProfile()))
                    .header("Cache-Control", "no-store")
                    .build();
        } catch (FederationServerProfileService.ProfileException exception) {
            return Response.status(exception.status())
                    .entity(Map.of("success", false, "message", exception.getMessage()))
                    .header("Cache-Control", "no-store")
                    .build();
        } catch (FederationServerProfileImageStore.ImageException exception) {
            return Response.serverError()
                    .entity(Map.of("success", false, "message", exception.getMessage()))
                    .header("Cache-Control", "no-store")
                    .build();
        } catch (IllegalStateException exception) {
            return Response.serverError()
                    .entity(Map.of("success", false, "message", exception.getMessage()))
                    .header("Cache-Control", "no-store")
                    .build();
        }
    }

    @GET
    @Path("/image")
    @Produces("image/png")
    @Blocking
    public Response getPublicImage() {
        try {
            Optional<byte[]> image = profiles.publicProfileImage();
            if (image.isEmpty()) {
                return Response.status(Response.Status.NOT_FOUND)
                        .header("Cache-Control", "no-store")
                        .build();
            }
            return Response.ok(image.get())
                    .type("image/png")
                    .header("Cache-Control", "no-store")
                    .header("X-Content-Type-Options", "nosniff")
                    .header("Content-Disposition", "inline; filename=\"server-profile.png\"")
                    .build();
        } catch (FederationServerProfileService.ProfileException exception) {
            return Response.status(exception.status())
                    .entity(Map.of("success", false, "message", exception.getMessage()))
                    .type(MediaType.APPLICATION_JSON)
                    .header("Cache-Control", "no-store")
                    .build();
        } catch (FederationServerProfileImageStore.ImageException exception) {
            return Response.serverError()
                    .entity(Map.of("success", false, "message", exception.getMessage()))
                    .type(MediaType.APPLICATION_JSON)
                    .header("Cache-Control", "no-store")
                    .build();
        }
    }
}
