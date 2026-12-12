package org.benchmark.controller.admin;

import io.smallrye.common.annotation.Blocking;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.benchmark.identity.FederationAllianceService;

import java.util.Map;

@Path("/api/federation/v1/alliances")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
public class FederationAllianceProtocolResource {
    @Inject
    FederationAllianceService alliances;

    public record AcceptanceRequest(String serverId, String keyId, String signature) {
    }

    @POST
    @Path("/proposals")
    @Blocking
    public Response receiveProposal(String rawProposal) {
        try {
            FederationAllianceService.ProposalResult result = alliances.receiveProposalJson(rawProposal);
            return Response.status(202)
                    .entity(Map.of("success", true, "proposal", result))
                    .header("Cache-Control", "no-store")
                    .build();
        } catch (FederationAllianceService.FederationException exception) {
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

    @POST
    @Path("/{allianceId}/acceptance")
    @Blocking
    public Response receiveAcceptance(
            @PathParam("allianceId") String allianceId,
            AcceptanceRequest request) {
        if (request == null) {
            return Response.status(400)
                    .entity(Map.of("success", false, "message", "La aceptación está incompleta."))
                    .header("Cache-Control", "no-store")
                    .build();
        }
        try {
            FederationAllianceService.AcceptanceResult result = alliances.receiveAcceptance(
                    allianceId, request.serverId(), request.keyId(), request.signature());
            return Response.ok(Map.of("success", true, "acceptance", result))
                    .header("Cache-Control", "no-store")
                    .build();
        } catch (FederationAllianceService.FederationException exception) {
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
