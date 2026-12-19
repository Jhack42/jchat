package org.benchmark.controller.login.appkotlin;

import jakarta.inject.Inject;
import io.smallrye.common.annotation.Blocking;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;
import org.benchmark.auth.AuthService;
import org.benchmark.auth.QrLoginService;
import org.benchmark.controller.login.AuthControllerSupport;
import org.benchmark.controller.login.AuthRequests.LoginRequest;
import org.benchmark.auth.AuthSession;
import org.benchmark.identity.IdentityDevice;
import org.benchmark.identity.RealtimeRevocationService;
import org.jboss.logging.Logger;

import java.util.Map;
import java.util.UUID;
import java.time.Instant;

@Path("/api/mobile/auth")
public class MobileAuthController {
    private static final Logger LOG = Logger.getLogger(MobileAuthController.class);

    @Inject
    AuthService auth;

    @Inject
    AuthControllerSupport support;

    @Inject
    QrLoginService qrLoginService;

    @Inject
    EntityManager entityManager;

    @Inject
    RealtimeRevocationService realtimeRevocationService;

    @POST
    @Path("/login")
    public Response login(LoginRequest request) {
        try {
            AuthService.LoginResult result = auth.login(request == null ? null : request.email(),
                    request == null ? null : request.password(), true);
            return Response.ok(Map.of(
                    "success", true,
                    "message", "Login exitoso",
                    "user", auth.userDto(result.user(), false),
                    "token", result.token()
            )).build();
        } catch (AuthService.AuthException e) {
            return support.loginError(e, false);
        } catch (RuntimeException e) {
            return support.unexpectedLoginError(e);
        }
    }

    @POST
    @Path("/logout")
    public Response logout(@Context HttpHeaders headers) {
        String token = support.bearerToken(headers);
        if (token == null) {
            return support.error(400, "Token requerido");
        }
        auth.revoke(token);
        return Response.ok(Map.of("success", true, "message", "Sesión cerrada exitosamente")).build();
    }

    @GET
    @Path("/check")
    public Response check(@Context HttpHeaders headers) {
        return support.check(headers, false);
    }

    @GET
    @Path("/linked-devices")
    public Response linkedDevices(@Context HttpHeaders headers) {
        String token = support.bearerToken(headers);
        if (token == null || !auth.isMobileSession(token)) {
            return support.error(401, "Se requiere una sesión activa de la app móvil");
        }
        try {
            return Response.ok(Map.of("success", true, "devices", auth.linkedDevices(token))).build();
        } catch (AuthService.AuthException e) {
            return support.error(e.status(), e.getMessage());
        }
    }

    @DELETE
    @Path("/linked-devices/{sessionId}")
    @Transactional
    public Response revokeLinkedDevice(@Context HttpHeaders headers, @PathParam("sessionId") String sessionId) {
        String token = support.bearerToken(headers);
        if (token == null || !auth.isMobileSession(token)) {
            return support.error(401, "Se requiere una sesión activa de la app móvil");
        }
        try {
            AuthSession session = entityManager.find(
                    AuthSession.class,
                    sessionId,
                    LockModeType.PESSIMISTIC_WRITE);
            auth.revokeLinkedDevice(token, UUID.fromString(sessionId).toString());
            RealtimeRevocationService.RevocationResult revocation =
                    RealtimeRevocationService.RevocationResult.skipped();
            if (session != null && session.deviceId != null) {
                IdentityDevice device = entityManager.find(
                        IdentityDevice.class,
                        session.deviceId,
                        LockModeType.PESSIMISTIC_WRITE);
                if (device != null && "ACTIVE".equals(device.status) && "WEB".equals(device.type)) {
                    LOG.infof(
                            "Frontend revocation requested: sessionId=%s identityId=%s deviceId=%s",
                            sessionId,
                            device.identityId,
                            device.id);
                    device.status = "REVOKED";
                    device.revokedAt = Instant.now();
                    entityManager.merge(device);
                    revocation = realtimeRevocationService.disconnect(device.identityId, device.id);
                }
            }
            return Response.ok(Map.of(
                    "success", true,
                    "message", "Dispositivo desvinculado",
                    "realtimeGatewayReached", revocation.gatewayReached(),
                    "realtimeDisconnected", revocation.disconnected(),
                    "realtimeHttpStatus", revocation.httpStatus(),
                    "realtimeResponse", revocation.response(),
                    "realtimeAdminTokenConfigured", revocation.adminTokenConfigured(),
                    "realtimeBaseUrl", revocation.baseUrl(),
                    "realtimeReason", revocation.reason())).build();
        } catch (IllegalArgumentException e) {
            return support.error(400, "Identificador de sesión inválido");
        } catch (AuthService.AuthException e) {
            return support.error(e.status(), e.getMessage());
        }
    }

    @POST
    @Path("/qr/details")
    public Response qrLoginDetails(@Context HttpHeaders headers, QrApprovalRequest request) {
        String token = support.bearerToken(headers);
        if (token == null) {
            return support.error(401, "Autenticación requerida");
        }
        try {
            return Response.ok(qrLoginService.details(token,
                    request == null ? null : request.challengeId(),
                    request == null ? null : request.secret())).build();
        } catch (jakarta.ws.rs.WebApplicationException e) {
            return e.getResponse();
        } catch (AuthService.AuthException e) {
            return support.error(e.status(), e.getMessage());
        }
    }

    @POST
    @Path("/qr/approve")
    public Response approveQrLogin(@Context HttpHeaders headers, QrApprovalRequest request) {
        String token = support.bearerToken(headers);
        if (token == null) {
            return support.error(401, "Autenticación requerida");
        }
        try {
            return Response.ok(qrLoginService.approve(token,
                    request == null ? null : request.challengeId(),
                    request == null ? null : request.secret())).build();
        } catch (jakarta.ws.rs.WebApplicationException e) {
            return e.getResponse();
        } catch (AuthService.AuthException e) {
            return support.error(e.status(), e.getMessage());
        }
    }

    @POST
    @Path("/qr/reject")
    public Response rejectQrLogin(@Context HttpHeaders headers, QrApprovalRequest request) {
        String token = support.bearerToken(headers);
        if (token == null) {
            return support.error(401, "Autenticación requerida");
        }
        try {
            return Response.ok(qrLoginService.reject(token,
                    request == null ? null : request.challengeId(),
                    request == null ? null : request.secret())).build();
        } catch (jakarta.ws.rs.WebApplicationException e) {
            return e.getResponse();
        } catch (AuthService.AuthException e) {
            return support.error(e.status(), e.getMessage());
        }
    }

    public record QrApprovalRequest(String challengeId, String secret) {
    }

    @POST
    @Path("/resend-verification")
    @Blocking
    public Response resendVerification(Map<String, String> request, @Context HttpHeaders headers) {
        return support.resendVerification(request, support.verificationFrontendOrigin(headers));
    }
}
