package org.benchmark.identity;

import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;

import java.util.Map;

@Path("/.well-known/jwks.json")
@Produces(MediaType.APPLICATION_JSON)
public class JwksResource {
    @Inject
    RealtimeJwtService realtimeJwtService;

    @GET
    public Map<String, Object> jwks() {
        return realtimeJwtService.jwks();
    }
}
