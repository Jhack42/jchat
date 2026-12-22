package org.benchmark.controller.login.appkotlin;

import jakarta.inject.Inject;
import io.smallrye.common.annotation.Blocking;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;
import org.benchmark.auth.AuthService;
import org.benchmark.auth.UserAccount;
import org.benchmark.auth.QrLoginService;
import org.benchmark.controller.login.AuthControllerSupport;
import org.benchmark.controller.login.AuthRequests.LoginRequest;
import org.benchmark.auth.AuthSession;
import org.benchmark.identity.IdentityDevice;
import org.benchmark.identity.IdentityOperationChallenge;
import org.benchmark.identity.RealtimeRevocationService;
import org.benchmark.identity.SessionRevocationConfirmationService;
import org.jboss.logging.Logger;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.UUID;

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

    @Inject
    SessionRevocationConfirmationService revocationConfirmations;

    @POST
    @Path("/login")
    public Response login(LoginRequest request) {
        try {
            AuthService.LoginResult result = auth.login(request == null ? null : request.email(),
                    request == null ? null : request.password(), true);
            return Response.ok(Map.of(
                    "success", true,
                    "message", "Login exitoso",
                    "user", auth.userDto(result.user(), true),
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

    private UUID recoverWebDeviceId(Long userId) {
        if (userId == null) return null;
        java.util.List<IdentityOperationChallenge> challenges = entityManager.createQuery(
                        "FROM IdentityOperationChallenge c "
                                + "WHERE c.userId = :userId "
                                + "AND c.operation = 'REGISTER_WEB_DEVICE' "
                                + "AND c.consumedAt IS NOT NULL "
                                + "ORDER BY c.createdAt DESC",
                        IdentityOperationChallenge.class)
                .setParameter("userId", userId)
                .setMaxResults(10)
                .getResultList();
        java.util.Set<UUID> candidates = new java.util.LinkedHashSet<>();
        for (IdentityOperationChallenge challenge : challenges) {
            IdentityDevice device = entityManager.find(
                    IdentityDevice.class,
                    challenge.deviceId);
            if (device != null
                    && "WEB".equals(device.type)
                    && "ACTIVE".equals(device.status)) {
                candidates.add(device.id);
            }
        }
        return candidates.size() == 1 ? candidates.iterator().next() : null;
    }

    @GET
    @Path("/check")
    public Response check(@Context HttpHeaders headers) {
        return support.check(headers, true);
    }

    @PUT
    @Path("/username")
    @Transactional
    public Response updateUsername(
            @Context HttpHeaders headers,
            UsernameUpdateRequest request) {
        String token = support.bearerToken(headers);
        if (token == null || !auth.isMobileSession(token)) {
            return support.error(401, "Se requiere una sesión activa de la app móvil");
        }
        UserAccount current = auth.currentUser(token).orElse(null);
        if (current == null) {
            return support.error(401, "Autenticación requerida");
        }

        String username = request == null || request.username() == null
                ? ""
                : request.username().trim();
        if (!username.matches("^[a-zA-Z0-9_]{3,50}$")) {
            return support.error(
                    400,
                    "El nombre de usuario debe tener entre 3 y 50 caracteres y usar solo letras, números o guiones bajos");
        }

        UserAccount user = entityManager.find(
                UserAccount.class,
                current.id,
                LockModeType.PESSIMISTIC_WRITE);
        if (user == null) {
            return support.error(401, "La cuenta ya no está disponible");
        }
        if (!username.equals(user.username)) {
            boolean alreadyTaken = !entityManager.createQuery(
                            "SELECT u.id FROM UserAccount u "
                                    + "WHERE LOWER(u.username) = LOWER(:username) AND u.id <> :userId",
                            Long.class)
                    .setParameter("username", username)
                    .setParameter("userId", user.id)
                    .setMaxResults(1)
                    .getResultList()
                    .isEmpty();
            if (alreadyTaken) {
                return support.error(409, "Ese nombre de usuario ya está en uso");
            }
            user.username = username;
            user.updatedAt = LocalDateTime.now();
            user.updatedBy = "MOBILE";
            entityManager.flush();
        }

        return Response.ok(Map.of(
                        "success", true,
                        "user", auth.userDto(user, true)))
                .header("Cache-Control", "no-store")
                .build();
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
            UUID parsedSessionId = UUID.fromString(sessionId);
            UserAccount user = auth.currentUser(token)
                    .orElseThrow(() -> new AuthService.AuthException(401, "Autenticación requerida"));
            if (session == null || !session.userId.equals(user.id)) {
                throw new AuthService.AuthException(404, "Dispositivo vinculado no encontrado");
            }
            if (session.revoked) {
                throw new AuthService.AuthException(409, "La sesión ya fue cerrada");
            }
            session.revoked = true;
            entityManager.merge(session);
            if ("WEB".equals(session.deviceType) && session.deviceId == null) {
                session.deviceId = recoverWebDeviceId(user.id);
                if (session.deviceId != null) {
                    LOG.infof(
                            "Recovered Web device binding: sessionId=%s deviceId=%s",
                            parsedSessionId,
                            session.deviceId);
                    IdentityDevice recovered = entityManager.find(
                            IdentityDevice.class,
                            session.deviceId);
                    if (recovered != null) {
                        session.identityId = recovered.identityId;
                    }
                    entityManager.merge(session);
                }
            }
            revocationConfirmations.request(parsedSessionId.toString());
            RealtimeRevocationService.RevocationResult revocation =
                    realtimeRevocationService.notLinked();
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

    @GET
    @Path("/linked-devices/{sessionId}/revocation-status")
    public Response revocationStatus(@Context HttpHeaders headers, @PathParam("sessionId") String sessionId) {
        String token = support.bearerToken(headers);
        if (token == null || !auth.isMobileSession(token)) {
            return support.error(401, "Se requiere una sesión activa de la app móvil");
        }
        try {
            UUID parsedSessionId = UUID.fromString(sessionId);
            AuthSession session = entityManager.find(AuthSession.class, parsedSessionId.toString());
            var currentUser = auth.currentUser(token).orElse(null);
            if (session != null && currentUser != null && !session.userId.equals(currentUser.id)) {
                    return support.error(403, "La sesión no pertenece a esta cuenta");
            }
            boolean confirmed = revocationConfirmations.isConfirmed(parsedSessionId.toString());
            if (session != null && session.revoked) {
                confirmed = true;
            }
            if (!confirmed && session != null && session.revoked && session.deviceId != null) {
                IdentityDevice device = entityManager.find(IdentityDevice.class, session.deviceId);
                confirmed = device != null && "REVOKED".equals(device.status);
            }
            return Response.ok(Map.of(
                    "success", true,
                    "confirmed", confirmed,
                    "sessionRevoked", session == null || session.revoked)).build();
        } catch (IllegalArgumentException e) {
            return support.error(400, "Identificador de sesión inválido");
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

    public record UsernameUpdateRequest(String username) {
    }

    @POST
    @Path("/resend-verification")
    @Blocking
    public Response resendVerification(Map<String, String> request, @Context HttpHeaders headers) {
        return support.resendVerification(request, support.verificationFrontendOrigin(headers));
    }
}
