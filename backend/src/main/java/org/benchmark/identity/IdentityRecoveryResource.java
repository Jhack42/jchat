package org.benchmark.identity;

import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.benchmark.auth.AuthService;
import org.benchmark.auth.AuthSession;
import org.benchmark.auth.UserAccount;
import org.benchmark.controller.login.AuthControllerSupport;

import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Path("/api/identities")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
public class IdentityRecoveryResource {
    private static final long CHALLENGE_TTL_SECONDS = 300;
    private static final short PROTOCOL_VERSION = 1;
    private static final List<String> OPERATIONS =
            List.of("REGISTER_RECOVERY_KEY", "REVOKE_RECOVERY_KEY", "BIND_REST_SESSION");

    @Inject
    EntityManager entityManager;

    @Inject
    AuthService auth;

    @Inject
    AuthControllerSupport authControllerSupport;

    @GET
    @Path("/recovery-key")
    @Transactional
    public RecoveryKeyStatus status(@Context HttpHeaders headers) throws Exception {
        UserAccount user = authenticatedVerifiedUser(headers);
        Identity identity = identityFor(user, false);
        List<IdentityRecoveryKey> keys = entityManager.createQuery(
                        "FROM IdentityRecoveryKey k WHERE k.identityId = :identityId "
                                + "ORDER BY k.registeredAt DESC",
                        IdentityRecoveryKey.class)
                .setParameter("identityId", identity.id)
                .setMaxResults(1)
                .getResultList();
        if (keys.isEmpty()) {
            return new RecoveryKeyStatus(false, "UNCONFIGURED", null, null, null, null, null);
        }
        IdentityRecoveryKey key = keys.get(0);
        return new RecoveryKeyStatus(
                "ACTIVE".equals(key.status),
                key.status,
                key.keyId,
                IdentityCrypto.encode(key.publicKey),
                key.protocolVersion,
                key.registeredAt.toString(),
                key.revokedAt == null ? null : key.revokedAt.toString());
    }

    @POST
    @Path("/recovery-key/registration-challenges")
    @Transactional
    public OperationChallenge registrationChallenge(
            @Context HttpHeaders headers,
            RecoveryKeyRequest request) throws Exception {
        UserAccount user = authenticatedVerifiedUser(headers);
        AuthSession session = requireCurrentSession(headers, user);
        Identity identity = identityFor(user, true);
        requireBoundSession(session, identity);
        require(request != null, 400, "Solicitud incompleta");
        byte[] publicKey = decodeKey(request.recoveryPublicKey());
        String keyId = IdentityCrypto.recoveryKeyId(publicKey);
        require(keyWithKeyIdExists(identity.id, keyId) == false, 409,
                "Esta Recovery Key ya fue registrada anteriormente");
        require(activeRecoveryKey(identity.id, false) == null, 409,
                "La identidad ya tiene una Recovery Key activa");
        return createChallenge(
                user, identity, session, "REGISTER_RECOVERY_KEY", session.deviceId, keyId, publicKey);
    }

    @POST
    @Path("/recovery-key/confirm")
    @Transactional
    public RecoveryKeyStatus confirmRegistration(
            @Context HttpHeaders headers,
            RecoveryProofRequest request) throws Exception {
        require(request != null && request.challengeId() != null, 400, "Identificador de desafío requerido");
        UserAccount user = authenticatedVerifiedUser(headers);
        AuthSession session = requireCurrentSession(headers, user);
        IdentityOperationChallenge challenge = lockChallenge(request.challengeId());
        require(challenge != null && challenge.userId.equals(user.id)
                        && "REGISTER_RECOVERY_KEY".equals(challenge.operation),
                404, "Desafío de registro no encontrado");
        validateChallenge(challenge, session);

        Identity identity = identityFor(user, true);
        require(identity.id.equals(challenge.identityId), 409, "La identidad del desafío cambió");
        IdentityDevice device = activeDevice(identity.id, challenge.deviceId, true);
        byte[] nonce = decodeNonce(request.nonce());
        require(MessageDigest.isEqual(challenge.nonce, nonce)
                        && MessageDigest.isEqual(challenge.nonceHash, IdentityCrypto.sha256(nonce)),
                400, "Desafío inválido");
        require(challenge.recoveryPublicKey != null && challenge.recoveryKeyId != null, 400,
                "El desafío no contiene una Recovery Key");
        require(activeRecoveryKey(identity.id, false) == null, 409,
                "La identidad ya tiene una Recovery Key activa");
        require(!keyWithKeyIdExists(identity.id, challenge.recoveryKeyId), 409,
                "Esta Recovery Key ya fue registrada anteriormente");

        String identityRef = IdentityCrypto.identityRef(identity.publicKey);
        String encodedNonce = IdentityCrypto.encode(nonce);
        String encodedRecoveryKey = IdentityCrypto.encode(challenge.recoveryPublicKey);
        byte[] context = IdentityCrypto.recoveryRegistrationContext(
                challenge.operation,
                challenge.id.toString(),
                user.id,
                challenge.sessionId,
                identityRef,
                identity.id.toString(),
                device.id.toString(),
                challenge.serverId.toString(),
                challenge.expiresAt.getEpochSecond(),
                encodedNonce,
                challenge.recoveryKeyId,
                encodedRecoveryKey);
        byte[] identitySignature = decodeSignature(request.identitySignature());
        byte[] deviceSignature = decodeSignature(request.deviceSignature());
        byte[] recoverySignature = decodeSignature(request.recoverySignature());
        require(IdentityCrypto.verify(
                        identity.publicKey,
                        IdentityCrypto.recoveryAuthorizationMessage(context),
                        identitySignature),
                401, "La autorización de la Active Identity Key no es válida");
        require(IdentityCrypto.verify(
                        device.signingPublicKey,
                        IdentityCrypto.recoveryDeviceMessage(context),
                        deviceSignature),
                401, "La prueba de posesión del dispositivo no es válida");
        require(IdentityCrypto.verify(
                        challenge.recoveryPublicKey,
                        IdentityCrypto.recoveryProofMessage(context),
                        recoverySignature),
                401, "La prueba de posesión de la Recovery Key no es válida");

        Instant now = Instant.now();
        IdentityRecoveryKey key = new IdentityRecoveryKey();
        key.id = UUID.randomUUID();
        key.identityId = identity.id;
        key.keyId = challenge.recoveryKeyId;
        key.publicKey = challenge.recoveryPublicKey;
        key.protocolVersion = PROTOCOL_VERSION;
        key.status = "ACTIVE";
        key.registeredAt = now;
        entityManager.persist(key);
        entityManager.flush();
        entityManager.persist(recoveryEvent(
                identity,
                device,
                key.keyId,
                "REGISTERED",
                challenge,
                context,
                identitySignature,
                deviceSignature,
                recoverySignature,
                now));
        challenge.consumedAt = now;
        entityManager.flush();
        return new RecoveryKeyStatus(
                true,
                key.status,
                key.keyId,
                IdentityCrypto.encode(key.publicKey),
                key.protocolVersion,
                key.registeredAt.toString(),
                null);
    }

    @POST
    @Path("/recovery-key/revocation-challenges")
    @Transactional
    public OperationChallenge revocationChallenge(@Context HttpHeaders headers) throws Exception {
        UserAccount user = authenticatedVerifiedUser(headers);
        AuthSession session = requireCurrentSession(headers, user);
        Identity identity = identityFor(user, true);
        requireBoundSession(session, identity);
        IdentityRecoveryKey active = activeRecoveryKey(identity.id, true);
        require(active != null, 409, "No hay una Recovery Key activa para revocar");
        return createChallenge(
                user,
                identity,
                session,
                "REVOKE_RECOVERY_KEY",
                session.deviceId,
                active.keyId,
                active.publicKey);
    }

    @POST
    @Path("/recovery-key/revoke")
    @Transactional
    public RecoveryKeyStatus revoke(
            @Context HttpHeaders headers,
            IdentityProofRequest request) throws Exception {
        require(request != null && request.challengeId() != null, 400, "Identificador de desafío requerido");
        UserAccount user = authenticatedVerifiedUser(headers);
        AuthSession session = requireCurrentSession(headers, user);
        IdentityOperationChallenge challenge = lockChallenge(request.challengeId());
        require(challenge != null && challenge.userId.equals(user.id)
                        && "REVOKE_RECOVERY_KEY".equals(challenge.operation),
                404, "Desafío de revocación no encontrado");
        validateChallenge(challenge, session);

        Identity identity = identityFor(user, true);
        require(identity.id.equals(challenge.identityId), 409, "La identidad del desafío cambió");
        IdentityDevice device = activeDevice(identity.id, challenge.deviceId, true);
        byte[] nonce = decodeNonce(request.nonce());
        require(MessageDigest.isEqual(challenge.nonce, nonce)
                        && MessageDigest.isEqual(challenge.nonceHash, IdentityCrypto.sha256(nonce)),
                400, "Desafío inválido");
        IdentityRecoveryKey key = activeRecoveryKey(identity.id, true);
        require(key != null && key.keyId.equals(challenge.recoveryKeyId)
                        && MessageDigest.isEqual(key.publicKey, challenge.recoveryPublicKey),
                409, "La Recovery Key activa cambió desde que se creó el desafío");

        byte[] context = IdentityCrypto.recoveryRegistrationContext(
                challenge.operation,
                challenge.id.toString(),
                user.id,
                challenge.sessionId,
                IdentityCrypto.identityRef(identity.publicKey),
                identity.id.toString(),
                device.id.toString(),
                challenge.serverId.toString(),
                challenge.expiresAt.getEpochSecond(),
                IdentityCrypto.encode(nonce),
                challenge.recoveryKeyId,
                IdentityCrypto.encode(challenge.recoveryPublicKey));
        byte[] identitySignature = decodeSignature(request.identitySignature());
        byte[] deviceSignature = decodeSignature(request.deviceSignature());
        require(IdentityCrypto.verify(
                        identity.publicKey,
                        IdentityCrypto.recoveryAuthorizationMessage(context),
                        identitySignature),
                401, "La autorización de la Active Identity Key no es válida");
        require(IdentityCrypto.verify(
                        device.signingPublicKey,
                        IdentityCrypto.recoveryDeviceMessage(context),
                        deviceSignature),
                401, "La prueba de posesión del dispositivo no es válida");

        Instant now = Instant.now();
        key.status = "REVOKED";
        key.revokedAt = now;
        challenge.consumedAt = now;
        entityManager.persist(recoveryEvent(
                identity,
                device,
                key.keyId,
                "REVOKED",
                challenge,
                context,
                identitySignature,
                deviceSignature,
                null,
                now));
        entityManager.flush();
        return new RecoveryKeyStatus(
                false,
                key.status,
                key.keyId,
                IdentityCrypto.encode(key.publicKey),
                key.protocolVersion,
                key.registeredAt.toString(),
                key.revokedAt.toString());
    }

    @POST
    @Path("/sessions/device-bind-challenges")
    @Transactional
    public OperationChallenge sessionDeviceBindChallenge(
            @Context HttpHeaders headers,
            SessionDeviceRequest request) throws Exception {
        require(request != null && request.deviceId() != null, 400, "Dispositivo requerido");
        UserAccount user = authenticatedVerifiedUser(headers);
        AuthSession session = requireCurrentSession(headers, user);
        Identity identity = identityFor(user, true);
        IdentityDevice device = activeDevice(identity.id, request.deviceId(), true);
        require(!request.deviceId().equals(session.deviceId), 409,
                "La sesión ya está vinculada a este dispositivo");
        return createChallenge(
                user, identity, session, "BIND_REST_SESSION", device.id, null, null);
    }

    @POST
    @Path("/sessions/device-bind")
    @Transactional
    public SessionBindingResult bindSessionDevice(
            @Context HttpHeaders headers,
            IdentityProofRequest request) throws Exception {
        require(request != null && request.challengeId() != null, 400, "Identificador de desafío requerido");
        UserAccount user = authenticatedVerifiedUser(headers);
        AuthSession session = requireCurrentSession(headers, user);
        IdentityOperationChallenge challenge = lockChallenge(request.challengeId());
        require(challenge != null && challenge.userId.equals(user.id)
                        && "BIND_REST_SESSION".equals(challenge.operation),
                404, "Desafío de vinculación no encontrado");
        validateChallenge(challenge, session);

        Identity identity = identityFor(user, true);
        require(identity.id.equals(challenge.identityId), 409, "La identidad del desafío cambió");
        IdentityDevice device = activeDevice(identity.id, challenge.deviceId, true);
        byte[] nonce = decodeNonce(request.nonce());
        require(MessageDigest.isEqual(challenge.nonce, nonce)
                        && MessageDigest.isEqual(challenge.nonceHash, IdentityCrypto.sha256(nonce)),
                400, "Desafío inválido");
        byte[] context = IdentityCrypto.sessionBindingContext(
                challenge.id.toString(),
                user.id,
                session.id,
                IdentityCrypto.identityRef(identity.publicKey),
                identity.id.toString(),
                device.id.toString(),
                challenge.serverId.toString(),
                challenge.expiresAt.getEpochSecond(),
                IdentityCrypto.encode(nonce));
        byte[] deviceSignature = decodeSignature(request.deviceSignature());
        if (request.identitySignature() == null || request.identitySignature().isBlank()) {
            require(device.authorizedByDeviceId != null,
                    403, "El dispositivo no fue autorizado por otro dispositivo");
            IdentityDevice approver = entityManager.find(
                    IdentityDevice.class, device.authorizedByDeviceId);
            require(approver != null && approver.identityId.equals(identity.id)
                            && "ACTIVE".equals(approver.status),
                    403, "El dispositivo aprobador ya no está activo");
        } else {
            byte[] identitySignature = decodeSignature(request.identitySignature());
            require(IdentityCrypto.verify(
                            identity.publicKey,
                            IdentityCrypto.identitySessionBindingMessage(context),
                            identitySignature),
                    401, "La autorización de la Active Identity Key no es válida");
        }
        require(IdentityCrypto.verify(
                        device.signingPublicKey,
                        IdentityCrypto.deviceSessionBindingMessage(context),
                        deviceSignature),
                401, "La prueba de posesión del dispositivo no es válida");

        challenge.consumedAt = Instant.now();
        String accessToken = auth.bindCurrentSessionToDevice(
                authControllerSupport.tokenFrom(headers), user, identity.id, device.id);
        return new SessionBindingResult(accessToken, identity.id, device.id);
    }

    private OperationChallenge createChallenge(
            UserAccount user,
            Identity identity,
            AuthSession session,
            String operation,
            UUID deviceId,
            String keyId,
            byte[] recoveryPublicKey) throws Exception {
        require(OPERATIONS.contains(operation), 400, "Operación no admitida");
        UUID serverId = localServerId();
        entityManager.createQuery(
                        "DELETE FROM IdentityOperationChallenge c "
                                + "WHERE c.consumedAt IS NULL AND c.expiresAt <= :now")
                .setParameter("now", Instant.now())
                .executeUpdate();
        byte[] nonce = new byte[32];
        new SecureRandom().nextBytes(nonce);
        Instant createdAt = Instant.now();
        IdentityOperationChallenge challenge = new IdentityOperationChallenge();
        challenge.id = UUID.randomUUID();
        challenge.userId = user.id;
        challenge.identityId = identity.id;
        challenge.sessionId = session.id;
        challenge.operation = operation;
        challenge.deviceId = deviceId;
        challenge.serverId = serverId;
        challenge.nonceHash = IdentityCrypto.sha256(nonce);
        challenge.nonce = nonce;
        challenge.recoveryKeyId = keyId;
        challenge.recoveryPublicKey = recoveryPublicKey;
        challenge.createdAt = createdAt;
        challenge.expiresAt = createdAt.plusSeconds(CHALLENGE_TTL_SECONDS);
        entityManager.persist(challenge);
        return new OperationChallenge(
                challenge.id,
                challenge.operation,
                user.id,
                session.id,
                identity.id,
                IdentityCrypto.identityRef(identity.publicKey),
                deviceId,
                serverId,
                challenge.expiresAt.getEpochSecond(),
                IdentityCrypto.encode(nonce),
                keyId,
                recoveryPublicKey == null ? null : IdentityCrypto.encode(recoveryPublicKey));
    }

    private IdentityRecoveryEvent recoveryEvent(
            Identity identity,
            IdentityDevice device,
            String recoveryKeyId,
            String type,
            IdentityOperationChallenge challenge,
            byte[] signedContext,
            byte[] identitySignature,
            byte[] deviceSignature,
            byte[] recoverySignature,
            Instant occurredAt) throws Exception {
        IdentityRecoveryEvent event = new IdentityRecoveryEvent();
        event.id = UUID.randomUUID();
        event.identityId = identity.id;
        event.recoveryKeyId = recoveryKeyId;
        event.eventType = type;
        event.challengeId = challenge.id;
        event.identityKeyId = IdentityCrypto.identityKeyId(identity.publicKey);
        event.identityPublicKey = identity.publicKey;
        event.devicePublicKey = device.signingPublicKey;
        event.signedContext = signedContext;
        event.identitySignature = identitySignature;
        event.deviceSignature = deviceSignature;
        event.recoverySignature = recoverySignature;
        event.protocolVersion = PROTOCOL_VERSION;
        event.occurredAt = occurredAt;
        return event;
    }

    void validateChallenge(IdentityOperationChallenge challenge, AuthSession session) {
        require(challenge.consumedAt == null && challenge.expiresAt.isAfter(Instant.now()),
                410, "El desafío expiró o ya fue utilizado");
        require(challenge.sessionId.equals(session.id), 403,
                "El desafío pertenece a otra sesión autenticada");
        if ("BIND_REST_SESSION".equals(challenge.operation)) {
            require(session.identityId == null || session.identityId.equals(challenge.identityId), 403,
                    "La sesión pertenece a otra identidad");
        } else {
            require(session.deviceId != null && session.deviceId.equals(challenge.deviceId), 403,
                    "El dispositivo autenticado no coincide con el desafío");
            require(session.identityId != null && session.identityId.equals(challenge.identityId), 403,
                    "La sesión no está vinculada a la identidad del desafío");
        }
    }

    private IdentityOperationChallenge lockChallenge(UUID challengeId) {
        return entityManager.find(
                IdentityOperationChallenge.class, challengeId, LockModeType.PESSIMISTIC_WRITE);
    }

    private AuthSession requireCurrentSession(HttpHeaders headers, UserAccount user) {
        String token = authControllerSupport.tokenFrom(headers);
        AuthSession session = auth.currentSessionForUpdate(token)
                .orElseThrow(() -> error(401, "Autenticación requerida"));
        require(session.userId.equals(user.id), 401, "La sesión no pertenece a esta cuenta");
        return session;
    }

    private void requireBoundSession(AuthSession session, Identity identity) {
        require(session.identityId != null && session.identityId.equals(identity.id)
                        && session.deviceId != null,
                409, "Vincula esta sesión a un dispositivo autorizado antes de continuar");
        activeDevice(identity.id, session.deviceId, true);
    }

    private Identity identityFor(UserAccount user, boolean lock) {
        UserIdentityLink link = entityManager.find(UserIdentityLink.class, user.id);
        require(link != null, 409, "La cuenta todavía no tiene una identidad vinculada");
        Identity identity = lock
                ? entityManager.find(Identity.class, link.identityId, LockModeType.PESSIMISTIC_WRITE)
                : entityManager.find(Identity.class, link.identityId);
        require(identity != null && "ACTIVE".equals(identity.status), 403, "La identidad no está activa");
        return identity;
    }

    private IdentityDevice activeDevice(UUID identityId, UUID deviceId, boolean lock) {
        IdentityDevice device = lock
                ? entityManager.find(IdentityDevice.class, deviceId, LockModeType.PESSIMISTIC_WRITE)
                : entityManager.find(IdentityDevice.class, deviceId);
        require(device != null && device.identityId.equals(identityId)
                        && "ACTIVE".equals(device.status),
                403, "El dispositivo no está autorizado");
        return device;
    }

    private IdentityRecoveryKey activeRecoveryKey(UUID identityId, boolean lock) {
        var query = entityManager.createQuery(
                        "FROM IdentityRecoveryKey k WHERE k.identityId = :identityId AND k.status = 'ACTIVE'",
                        IdentityRecoveryKey.class)
                .setParameter("identityId", identityId);
        if (lock) query.setLockMode(LockModeType.PESSIMISTIC_WRITE);
        return query.getResultList().stream().findFirst().orElse(null);
    }

    private boolean keyWithKeyIdExists(UUID identityId, String keyId) {
        return entityManager.createQuery(
                        "SELECT COUNT(k) FROM IdentityRecoveryKey k "
                                + "WHERE k.identityId = :identityId AND k.keyId = :keyId",
                        Long.class)
                .setParameter("identityId", identityId)
                .setParameter("keyId", keyId)
                .getSingleResult() > 0;
    }

    private UserAccount authenticatedVerifiedUser(HttpHeaders headers) {
        String token = authControllerSupport.tokenFrom(headers);
        UserAccount user = auth.currentUser(token).orElseThrow(() -> error(401, "Autenticación requerida"));
        require(user.emailVerified, 403, "Verifica el correo antes de administrar una identidad");
        return user;
    }

    private UUID localServerId() {
        List<?> ids = entityManager.createNativeQuery(
                        "SELECT servidor_id FROM public.servidor_instancia WHERE instancia_unica = TRUE")
                .getResultList();
        if (ids.size() != 1) {
            throw error(503, "Debe existir exactamente una instancia principal del servidor");
        }
        return UUID.fromString(ids.get(0).toString());
    }

    private static byte[] decodeKey(String encoded) {
        try {
            return IdentityCrypto.decodeKey(encoded);
        } catch (IllegalArgumentException exception) {
            throw error(400, "Clave pública Ed25519 inválida");
        }
    }

    private static byte[] decodeSignature(String encoded) {
        try {
            return IdentityCrypto.decodeSignature(encoded);
        } catch (IllegalArgumentException exception) {
            throw error(400, "Firma Ed25519 inválida");
        }
    }

    private static byte[] decodeNonce(String encoded) {
        try {
            return IdentityCrypto.decodeNonce(encoded);
        } catch (IllegalArgumentException exception) {
            throw error(400, "Desafío inválido");
        }
    }

    private static void require(boolean condition, int status, String message) {
        if (!condition) throw error(status, message);
    }

    private static WebApplicationException error(int status, String message) {
        return new WebApplicationException(Response.status(status)
                .entity(Map.of("success", false, "message", message))
                .type(MediaType.APPLICATION_JSON)
                .build());
    }

    public record RecoveryKeyRequest(String recoveryPublicKey) {
    }

    public record RecoveryProofRequest(
            UUID challengeId,
            String nonce,
            String identitySignature,
            String deviceSignature,
            String recoverySignature) {
    }

    public record IdentityProofRequest(
            UUID challengeId,
            String nonce,
            String identitySignature,
            String deviceSignature) {
    }

    public record SessionDeviceRequest(UUID deviceId) {
    }

    public record OperationChallenge(
            UUID challengeId,
            String operation,
            Long userId,
            String sessionId,
            UUID identityId,
            String identityRef,
            UUID deviceId,
            UUID serverId,
            long expiresAt,
            String nonce,
            String recoveryKeyId,
            String recoveryPublicKey) {
    }

    public record RecoveryKeyStatus(
            boolean configured,
            String status,
            String keyId,
            String publicKey,
            Short protocolVersion,
            String registeredAt,
            String revokedAt) {
    }

    public record SessionBindingResult(String accessToken, UUID identityId, UUID deviceId) {
    }
}
