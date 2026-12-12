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
import jakarta.ws.rs.core.UriInfo;
import org.benchmark.identity.FederationServerProfileService;

import java.util.Map;

@Path("/api/federation/v1/descriptor")
@Produces(MediaType.APPLICATION_JSON)
public class FederationServerDescriptorResource {
    @Inject
    FederationServerProfileService profiles;

    @GET
    @Blocking
    public Response get(
            @Context HttpHeaders headers,
            @Context UriInfo uriInfo) {
        try {
            return Response.ok(profiles.publicDescriptor(requestOrigin(headers, uriInfo)))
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

    private static String requestOrigin(HttpHeaders headers, UriInfo uriInfo) {
        String scheme = firstHeader(headers, "X-Forwarded-Proto");
        String host = firstHeader(headers, "X-Forwarded-Host");
        if (scheme == null) scheme = uriInfo.getBaseUri().getScheme();
        if (host == null) host = uriInfo.getBaseUri().getRawAuthority();
        return scheme + "://" + host;
    }

    private static String firstHeader(HttpHeaders headers, String name) {
        String value = headers.getHeaderString(name);
        if (value == null || value.isBlank()) return null;
        return value.split(",", 2)[0].strip();
    }
}
