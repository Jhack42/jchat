package org.benchmark.controller.admin;

import io.smallrye.common.annotation.Blocking;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.UriInfo;
import org.benchmark.auth.AuthService;
import org.benchmark.auth.UserAccount;
import org.benchmark.controller.login.AuthControllerSupport;
import org.benchmark.identity.FederationAllianceService;
import org.benchmark.identity.FederationRemoteServerClient;
import org.benchmark.identity.FederationServerProfileService;
import java.util.Map;
import java.util.Optional;

@Path("/api/admin/federation/alliances")
@Produces(MediaType.APPLICATION_JSON)
public class FederationAlliancesAdminResource {
    @Inject
    AuthService auth;

    @Inject
    AuthControllerSupport authSupport;

    @Inject
    FederationAllianceService alliances;

    @Inject
    FederationRemoteServerClient remoteServers;

    @Inject
    FederationServerProfileService profiles;

    public record ProposeRequest(String origin) {
    }

    public record RevokeRequest(String reasonCode) {
    }

    private record Authorization(UserAccount administrator, Response error) {
    }

    @GET
    @Blocking
    public Response list(@Context HttpHeaders headers) {
        Authorization authorization = authorize(headers);
        if (authorization.error() != null) return authorization.error();
        return Response.ok(Map.of("alliances", alliances.listAlliances()))
                .header("Cache-Control", "no-store")
                .build();
    }

    @POST
    @Path("/propose")
    @Consumes(MediaType.APPLICATION_JSON)
    @Blocking
    public Response propose(
            ProposeRequest request,
            @Context HttpHeaders headers,
            @Context UriInfo uriInfo) {
        Authorization authorization = authorize(headers);
        if (authorization.error() != null) return authorization.error();
        if (request == null || request.origin() == null || request.origin().isBlank()) {
            return authSupport.error(400, "Indica el dominio o la dirección del servidor.");
        }
        try {
            FederationRemoteServerClient.RemoteServer remote = remoteServers.discover(request.origin());
            String backendOrigin = headers.getHeaderString("X-JChat-Backend-Origin");
            if (backendOrigin == null || backendOrigin.isBlank()) {
                backendOrigin = uriInfo.getBaseUri().toString();
            }
            FederationServerProfileService.PublicDescriptor sender =
                    profiles.publicDescriptor(backendOrigin);
            FederationAllianceService.OutgoingProposal proposal = alliances.createOutgoingProposal(remote);
            String body = remoteServers.serialize(Map.of(
                    "document", proposal.document(),
                    "signature", proposal.signature(),
                    "senderDescriptor", sender));
            FederationRemoteServerClient.AcceptanceAcknowledgement acknowledgement =
                    remoteServers.sendProposal(remote, body);
            String status = "PENDING";
            if (acknowledgement != null) {
                FederationAllianceService.AcceptanceResult accepted = alliances.receiveAcceptance(
                        proposal.allianceId(),
                        acknowledgement.serverId(),
                        acknowledgement.keyId(),
                        acknowledgement.signature());
                status = accepted.status();
            }
            return Response.status(202)
                    .entity(Map.of(
                            "success", true,
                            "message", "Solicitud de alianza enviada.",
                            "proposal", Map.of(
                                    "allianceId", proposal.allianceId(),
                                    "status", status)))
                    .header("Cache-Control", "no-store")
                    .build();
        } catch (FederationRemoteServerClient.RemoteServerException exception) {
            return authSupport.error(exception.status(), exception.getMessage());
        } catch (FederationAllianceService.FederationException exception) {
            return authSupport.error(exception.status(), exception.getMessage());
        } catch (FederationServerProfileService.ProfileException exception) {
            return authSupport.error(exception.status(), exception.getMessage());
        } catch (IllegalStateException exception) {
            return authSupport.error(503, exception.getMessage());
        }
    }

    @POST
    @Path("/{allianceId}/accept")
    @Blocking
    public Response accept(
            @PathParam("allianceId") String allianceId,
            @Context HttpHeaders headers) {
        Authorization authorization = authorize(headers);
        if (authorization.error() != null) return authorization.error();
        try {
            FederationAllianceService.AllianceChange result = alliances.accept(allianceId);
            FederationAllianceService.AcceptanceDelivery delivery = alliances.acceptanceDelivery(allianceId);
            String body = remoteServers.serialize(Map.of(
                    "serverId", delivery.serverId(),
                    "keyId", delivery.keyId(),
                    "signature", delivery.signature()));
            try {
                remoteServers.sendAcceptance(delivery.origin(), allianceId, body);
            } catch (FederationRemoteServerClient.RemoteServerException exception) {
                return Response.ok(Map.of(
                                "success", true,
                                "synchronized", false,
                                "message", "La solicitud se aceptó aquí, pero no se pudo notificar al servidor remoto.",
                                "alliance", result))
                        .header("Cache-Control", "no-store")
                        .build();
            }
            return Response.ok(Map.of(
                            "success", true,
                            "synchronized", true,
                            "message", "Solicitud de alianza aceptada.",
                            "alliance", result))
                    .header("Cache-Control", "no-store")
                    .build();
        } catch (FederationAllianceService.FederationException exception) {
            return authSupport.error(exception.status(), exception.getMessage());
        } catch (IllegalStateException exception) {
            return authSupport.error(503, exception.getMessage());
        }
    }

    @POST
    @Path("/{allianceId}/revoke")
    @Consumes(MediaType.APPLICATION_JSON)
    @Blocking
    public Response revoke(
            @PathParam("allianceId") String allianceId,
            RevokeRequest request,
            @Context HttpHeaders headers) {
        Authorization authorization = authorize(headers);
        if (authorization.error() != null) return authorization.error();
        if (request == null) return authSupport.error(400, "Indica el motivo de revocación.");
        try {
            FederationAllianceService.AllianceChange result =
                    alliances.revoke(allianceId, request.reasonCode());
            return Response.ok(Map.of(
                            "success", true,
                            "message", "Alianza revocada localmente con un evento firmado.",
                            "alliance", result))
                    .header("Cache-Control", "no-store")
                    .build();
        } catch (FederationAllianceService.FederationException exception) {
            return authSupport.error(exception.status(), exception.getMessage());
        } catch (IllegalStateException exception) {
            return authSupport.error(503, exception.getMessage());
        }
    }

    private Authorization authorize(HttpHeaders headers) {
        Optional<UserAccount> current = auth.currentUser(authSupport.tokenFrom(headers));
        if (current.isEmpty()) {
            return new Authorization(null,
                    authSupport.error(401, "Debes iniciar sesión para administrar alianzas."));
        }
        if (!auth.isAdministrator(current.get().id)) {
            return new Authorization(null,
                    authSupport.error(403, "Solo un administrador puede administrar alianzas."));
        }
        return new Authorization(current.get(), null);
    }
}
