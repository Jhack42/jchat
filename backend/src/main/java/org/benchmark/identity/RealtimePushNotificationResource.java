package org.benchmark.identity;

import io.smallrye.common.annotation.Blocking;
import jakarta.inject.Inject;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Path("/api/internal/realtime")
@Produces(MediaType.APPLICATION_JSON)
@Blocking
public class RealtimePushNotificationResource {
    @Inject
    FirebasePushSender sender;

    @Inject
    PushEndpointService endpoints;

    @ConfigProperty(name = "realtime.admin.token")
    Optional<String> adminToken = Optional.empty();

    @POST
    @Path("/message-pending")
    public Response messagePending(
            @Context HttpHeaders headers,
            PendingRequest request) {
        if (!authorized(headers)) {
            return Response.status(401).entity("{\"error\":\"invalid_admin_token\"}")
                    .type(MediaType.APPLICATION_JSON).build();
        }
        if (request == null || request.identityId() == null
                || request.deviceId() == null || request.messageId() == null) {
            return Response.status(400).entity("{\"error\":\"invalid_request\"}")
                    .type(MediaType.APPLICATION_JSON).build();
        }
        sender.sendPending(
                request.identityId(),
                request.deviceId(),
                request.messageId(),
                request.conversationId());
        return Response.accepted().build();
    }

    @POST
    @Path("/call-targets")
    public Response callTargets(
            @Context HttpHeaders headers,
            CallTargetsRequest request) {
        if (!authorized(headers)) {
            return Response.status(401).entity("{\"error\":\"invalid_admin_token\"}")
                    .type(MediaType.APPLICATION_JSON).build();
        }
        if (request == null || request.identityId() == null
                || request.identityId().equals(new UUID(0, 0))
                || (request.deviceId() != null && request.deviceId().equals(new UUID(0, 0)))) {
            return Response.status(400).entity("{\"error\":\"invalid_request\"}")
                    .type(MediaType.APPLICATION_JSON).build();
        }
        return Response.ok(new CallTargetsResponse(
                endpoints.activeDeviceIdsFor(request.identityId(), request.deviceId()))).build();
    }

    @POST
    @Path("/call-pending")
    public Response callPending(
            @Context HttpHeaders headers,
            CallPendingRequest request) {
        if (!authorized(headers)) {
            return Response.status(401).entity("{\"error\":\"invalid_admin_token\"}")
                    .type(MediaType.APPLICATION_JSON).build();
        }
        if (!validCallPendingRequest(request, System.currentTimeMillis())) {
            return Response.status(400).entity("{\"error\":\"invalid_request\"}")
                    .type(MediaType.APPLICATION_JSON).build();
        }
        sender.sendIncomingCall(
                request.recipientIdentityId(),
                request.recipientDeviceId(),
                request.callId(),
                request.senderIdentityId(),
                request.senderDeviceId(),
                request.callType(),
                request.createdAt(),
                request.expiresAt());
        return Response.accepted().build();
    }

    static boolean validCallPendingRequest(CallPendingRequest request, long nowMillis) {
        return request != null
                && validId(request.callId())
                && validId(request.recipientIdentityId())
                && validId(request.recipientDeviceId())
                && validId(request.senderIdentityId())
                && validId(request.senderDeviceId())
                && !request.senderIdentityId().equals(request.recipientIdentityId())
                && "VOICE".equals(request.callType())
                && request.createdAt() <= nowMillis + 5_000
                && request.createdAt() >= nowMillis - 300_000
                && request.expiresAt() > request.createdAt()
                && request.expiresAt() - request.createdAt() <= 300_000
                && request.expiresAt() > nowMillis
                && request.expiresAt() - nowMillis <= 300_000;
    }

    private static boolean validId(UUID id) {
        return id != null && !id.equals(new UUID(0, 0));
    }

    private boolean authorized(HttpHeaders headers) {
        String configured = adminToken.orElse("");
        if (configured.length() < 32) {
            return false;
        }
        String provided = headers.getHeaderString("Authorization");
        if (provided == null || !provided.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return false;
        }
        byte[] configuredBytes = configured.getBytes(StandardCharsets.UTF_8);
        byte[] providedBytes = provided.substring(7).trim().getBytes(StandardCharsets.UTF_8);
        if (configuredBytes.length != providedBytes.length) {
            return false;
        }
        int mismatch = 0;
        for (int index = 0; index < configuredBytes.length; index++) {
            mismatch |= configuredBytes[index] ^ providedBytes[index];
        }
        return mismatch == 0;
    }

    public record PendingRequest(
            UUID identityId,
            UUID deviceId,
            UUID messageId,
            String conversationId) {
    }

    public record CallTargetsRequest(UUID identityId, UUID deviceId) {
    }

    public record CallTargetsResponse(List<UUID> deviceIds) {
    }

    public record CallPendingRequest(
            UUID callId,
            UUID recipientIdentityId,
            UUID recipientDeviceId,
            UUID senderIdentityId,
            UUID senderDeviceId,
            String callType,
            long createdAt,
            long expiresAt) {
    }
}
