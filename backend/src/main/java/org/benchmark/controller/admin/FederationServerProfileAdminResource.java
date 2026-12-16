package org.benchmark.controller.admin;

import io.smallrye.common.annotation.Blocking;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.benchmark.auth.AuthService;
import org.benchmark.auth.UserAccount;
import org.benchmark.controller.login.AuthControllerSupport;
import org.benchmark.identity.FederationServerProfileImageStore;
import org.benchmark.identity.FederationServerProfileService;
import org.benchmark.identity.RealtimeJwtService;

import java.util.Map;
import java.util.Optional;

@Path("/api/admin/federation/profile")
@Produces(MediaType.APPLICATION_JSON)
public class FederationServerProfileAdminResource {
    @Inject
    AuthService auth;

    @Inject
    AuthControllerSupport authSupport;

    @Inject
    FederationServerProfileService profiles;

    private record Authorization(Response error) {
    }

    public record ImageUpload(String dataUrl) {
    }

    @GET
    @Blocking
    public Response get(@Context HttpHeaders headers) {
        Authorization authorization = authorize(headers);
        if (authorization.error() != null) return authorization.error();
        try {
            return Response.ok(Map.of("profile", profiles.getSettings()))
                    .header("Cache-Control", "no-store")
                    .build();
        } catch (FederationServerProfileService.ProfileException exception) {
            return authSupport.error(exception.status(), exception.getMessage());
        }
    }

    @GET
    @Path("/image")
    @Produces("image/png")
    @Blocking
    public Response getImage(@Context HttpHeaders headers) {
        Authorization authorization = authorize(headers);
        if (authorization.error() != null) return authorization.error();
        try {
            Optional<byte[]> image = profiles.privateProfileImage();
            if (image.isEmpty()) {
                return Response.status(404)
                        .header("Cache-Control", "no-store")
                        .build();
            }
            return Response.ok(image.get())
                    .type("image/png")
                    .header("Cache-Control", "no-store")
                    .header("X-Content-Type-Options", "nosniff")
                    .header("Content-Disposition", "inline; filename=\"server-profile.png\"")
                    .build();
        } catch (FederationServerProfileImageStore.ImageException exception) {
            return authSupport.error(exception.status(), exception.getMessage());
        }
    }

    @PUT
    @Consumes(MediaType.APPLICATION_JSON)
    @Blocking
    public Response save(
            FederationServerProfileService.ProfileUpdate update,
            @Context HttpHeaders headers) {
        Authorization authorization = authorize(headers);
        if (authorization.error() != null) return authorization.error();
        try {
            return Response.ok(Map.of(
                            "success", true,
                            "message", "Perfil del servidor guardado.",
                            "profile", profiles.save(update)))
                    .header("Cache-Control", "no-store")
                    .build();
        } catch (FederationServerProfileService.ProfileException exception) {
            return authSupport.error(exception.status(), exception.getMessage());
        }
    }

    @POST
    @Path("/identity")
    @Blocking
    public Response setupIdentity(
            @Context HttpHeaders headers) {
        Authorization authorization = authorize(headers);
        if (authorization.error() != null) return authorization.error();
        try {
            return Response.ok(Map.of(
                            "success", true,
                            "message", "Identidad de firma del servidor configurada.",
                            "profile", profiles.enableFederation()))
                    .header("Cache-Control", "no-store")
                    .build();
        } catch (FederationServerProfileService.ProfileException exception) {
            return authSupport.error(exception.status(), exception.getMessage());
        } catch (IllegalStateException exception) {
            return authSupport.error(503, exception.getMessage());
        }
    }

    @POST
    @Path("/realtime-keys")
    @Blocking
    public Response generateRealtimeKeys(@Context HttpHeaders headers) {
        Authorization authorization = authorize(headers);
        if (authorization.error() != null) return authorization.error();
        try {
            return Response.ok(Map.of(
                            "success", true,
                            "message", "Claves de Realtime generadas correctamente. "
                                    + "Es necesario reiniciar Quarkus y Realtime Gateway (Rust) "
                                    + "para que ambos servicios carguen las nuevas claves.",
                            "profile", profiles.generateRealtimeKeys()))
                    .header("Cache-Control", "no-store")
                    .build();
        } catch (RealtimeJwtService.KeyGenerationException exception) {
            return authSupport.error(exception.status(), exception.getMessage());
        } catch (IllegalStateException exception) {
            return authSupport.error(503, exception.getMessage());
        }
    }

    @POST
    @Path("/image")
    @Consumes(MediaType.APPLICATION_JSON)
    @Blocking
    public Response uploadImage(
            ImageUpload request,
            @Context HttpHeaders headers) {
        Authorization authorization = authorize(headers);
        if (authorization.error() != null) return authorization.error();
        if (request == null) return authSupport.error(400, "Selecciona una imagen del servidor.");
        try {
            return Response.ok(Map.of(
                            "success", true,
                            "message", "Imagen del servidor cargada.",
                            "profile", profiles.uploadImage(request.dataUrl())))
                    .header("Cache-Control", "no-store")
                    .build();
        } catch (FederationServerProfileImageStore.ImageException exception) {
            return authSupport.error(exception.status(), exception.getMessage());
        } catch (FederationServerProfileService.ProfileException exception) {
            return authSupport.error(exception.status(), exception.getMessage());
        }
    }

    private Authorization authorize(HttpHeaders headers) {
        Optional<UserAccount> current = auth.currentUser(authSupport.tokenFrom(headers));
        if (current.isEmpty()) {
            return new Authorization(
                    authSupport.error(401, "Debes iniciar sesión para editar el perfil del servidor."));
        }
        if (!auth.isAdministrator(current.get().id)) {
            return new Authorization(
                    authSupport.error(403, "Solo un administrador puede editar el perfil del servidor."));
        }
        return new Authorization(null);
    }
}
