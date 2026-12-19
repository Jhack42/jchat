package org.benchmark.controller.login.nextjs;

import jakarta.inject.Inject;
import io.smallrye.common.annotation.Blocking;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;
import org.benchmark.auth.AuthService;
import org.benchmark.controller.login.AuthControllerSupport;
import org.benchmark.controller.login.AuthRequests.LoginRequest;
import org.benchmark.auth.AuthSession;
import org.benchmark.identity.IdentityDevice;
import org.benchmark.identity.RealtimeRevocationService;
import org.benchmark.identity.SessionRevocationConfirmationService;

import java.util.LinkedHashMap;
import java.util.Map;
import java.time.Instant;

@Path("/api/auth")
public class WebAuthController {
    @Inject
    AuthService auth;

    @Inject
    AuthControllerSupport support;

    @Inject
    EntityManager entityManager;

    @Inject
    RealtimeRevocationService realtimeRevocationService;

    @Inject
    SessionRevocationConfirmationService revocationConfirmations;

    @POST
    @Path("/login")
    public Response login(LoginRequest request) {
        try {
            AuthService.LoginResult result = auth.loginWeb(request == null ? null : request.email(),
                    request == null ? null : request.password());
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("success", true);
            body.put("message", "Login exitoso");
            body.put("redirectUrl", auth.redirectFor(result.user().id, request == null ? null : request.appSlug()));
            body.put("user", auth.userDto(result.user(), true));
            return Response.ok(body)
                    .header("Set-Cookie", support.authCookie(result.token(), AuthControllerSupport.TOKEN_TTL_SECONDS))
                    .build();
        } catch (AuthService.AuthException e) {
            return support.loginError(e, true);
        } catch (RuntimeException e) {
            return support.unexpectedLoginError(e);
        }
    }

    @GET
    @Path("/check")
    public Response check(@Context HttpHeaders headers) {
        return support.check(headers, true);
    }

    @POST
    @Path("/revocation/ack")
    @Transactional
    public Response acknowledgeRevocation(@Context HttpHeaders headers) {
        String token = support.tokenFrom(headers);
        String sessionId = auth.sessionIdFromToken(token);
        if (sessionId == null) {
            return support.error(401, "Sesión no válida");
        }
        AuthSession session = auth.currentSessionForUpdate(token).orElse(null);
        if (session != null) {
            if (session.deviceId != null) {
                IdentityDevice device = entityManager.find(
                        IdentityDevice.class,
                        session.deviceId,
                        LockModeType.PESSIMISTIC_WRITE);
                if (device != null && "WEB".equals(device.type) && "ACTIVE".equals(device.status)) {
                    device.status = "REVOKED";
                    device.revokedAt = Instant.now();
                    entityManager.merge(device);
                }
            }
            auth.revoke(token);
        }
        revocationConfirmations.markConfirmed(sessionId);
        return Response.ok(Map.of(
                "success", true,
                "message", "Revocación confirmada por el frontend",
                "sessionId", sessionId)).build();
    }

    @POST
    @Path("/logout")
    @Transactional
    public Response logout(@Context HttpHeaders headers) {
        String token = support.tokenFrom(headers);
        AuthSession session = auth.currentSession(token).orElse(null);
        if (session != null && session.deviceId != null) {
            IdentityDevice device = entityManager.find(
                    IdentityDevice.class,
                    session.deviceId,
                    LockModeType.PESSIMISTIC_WRITE);
            if (device != null && "WEB".equals(device.type) && "ACTIVE".equals(device.status)) {
                device.status = "REVOKED";
                device.revokedAt = Instant.now();
                entityManager.merge(device);
                realtimeRevocationService.disconnect(device.identityId, device.id);
            }
        }
        auth.revoke(token);
        return Response.ok(Map.of("success", true, "message", "Sesión cerrada exitosamente"))
                .header("Set-Cookie", support.authCookie("", 0))
                .header("Set-Cookie", support.clearLegacyAuthCookie())
                .build();
    }

    @POST
    @Path("/resend-verification")
    @Blocking
    public Response resendVerification(Map<String, String> request, @Context HttpHeaders headers,
            @HeaderParam("X-Frontend-Origin") String requestFrontendOrigin) {
        String frontendOrigin = requestFrontendOrigin == null
                ? support.verificationFrontendOrigin(headers)
                : support.frontendOrigin(requestFrontendOrigin);
        return support.resendVerification(request, frontendOrigin);
    }
}
