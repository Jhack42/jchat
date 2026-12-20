package org.benchmark.identity;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonAlias;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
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
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.time.LocalDateTime;

@Path("/api/identities")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
public class IdentityResource {
    private static final Logger LOG = Logger.getLogger(IdentityResource.class);
    private static final long CHALLENGE_TTL_SECONDS = 300;
    private static final List<String> DEVICE_TYPES = List.of("ANDROID", "IOS", "WEB", "DESKTOP", "UNKNOWN");

    @Inject
    EntityManager entityManager;

    @Inject
    AuthService auth;

    @Inject
    AuthControllerSupport authControllerSupport;

    @Inject
    RealtimeJwtService realtimeJwtService;

    @Inject
    RealtimeRevocationService realtimeRevocationService;

    @ConfigProperty(name = "realtime.admin.token")
    java.util.Optional<String> realtimeAdminToken = java.util.Optional.empty();

    @GET
    @Path("/current")
    @Transactional
    public Map<String, Object> currentIdentity(@Context HttpHeaders headers) throws Exception {
        AuthService.AuthenticationResult authentication = authenticatedSession(headers);
        UserAccount user = authentication.user();
        AuthSession session = authentication.session();
        require(user.emailVerified, 403, "Verifica el correo antes de administrar una identidad");
        UserIdentityLink link = entityManager.find(UserIdentityLink.class, user.id);
        if (link == null) {
            return Map.of(
                    "configured", false,
                    "userId", user.id,
                    "sessionId", session.id);
        }
        Identity identity = entityManager.find(Identity.class, link.identityId);
        require(identity != null, 409, "La identidad vinculada no está disponible");
        Map<String, Object> status = new LinkedHashMap<>();
        status.put("configured", true);
        status.put("userId", user.id);
        status.put("sessionId", session.id);
        status.put("identityId", identity.id);
        status.put("identityRef", IdentityCrypto.identityRef(identity.publicKey));
        status.put("status", identity.status);
        status.put("sessionDeviceId", session.deviceId);
        return status;
    }

    @GET
    @Path("/server")
    @Transactional
    public Map<String, Object> serverIdentity(@Context HttpHeaders headers) {
        authenticatedVerifiedUser(headers);
        return Map.of("serverId", localServerId());
    }

    @GET
    @Path("/realtime-route/{userId}")
    @Transactional
    public Map<String, Object> realtimeRoute(
            @PathParam("userId") Long userId,
            @Context HttpHeaders headers) throws Exception {
        authenticatedVerifiedUser(headers);
        UserIdentityLink link = entityManager.find(UserIdentityLink.class, userId);
        require(link != null, 404, "El usuario no tiene una identidad configurada");
        Identity identity = entityManager.find(Identity.class, link.identityId);
        require(identity != null && "ACTIVE".equals(identity.status),
                409, "La identidad del destinatario no está activa");
        List<IdentityDevice> devices = entityManager.createQuery(
                        "FROM IdentityDevice d WHERE d.identityId = :identityId "
                                + "AND d.status = 'ACTIVE' ORDER BY d.createdAt DESC",
                        IdentityDevice.class)
                .setParameter("identityId", identity.id)
                .getResultList();
        require(!devices.isEmpty(), 409, "El destinatario no tiene un dispositivo activo");
        IdentityDevice device = devices.get(0);
        List<Map<String, Object>> activeDevices = devices.stream()
                .map(activeDevice -> Map.<String, Object>of(
                        "deviceId", activeDevice.id,
                        "deviceName", activeDevice.name == null ? "" : activeDevice.name,
                        "signingPublicKey", IdentityCrypto.encode(activeDevice.signingPublicKey)))
                .toList();
        return Map.of(
                "identityId", identity.id,
                "identityRef", IdentityCrypto.identityRef(identity.publicKey),
                "deviceId", device.id,
                "deviceName", device.name == null ? "" : device.name,
                "activeDevices", activeDevices);
    }

    @POST
    @Path("/bootstrap-challenges")
    @Transactional
    public BootstrapChallenge bootstrapChallenge(
            @Context HttpHeaders headers,
            BootstrapChallengeRequest request) throws Exception {
        require(request != null, 400, "Clave pública de identidad requerida");
        UserAccount authenticatedUser = authenticatedVerifiedUser(headers);
        UserAccount user = entityManager.find(UserAccount.class, authenticatedUser.id, LockModeType.PESSIMISTIC_WRITE);
        if (entityManager.find(UserIdentityLink.class, user.id) != null) {
            throw error(409, "La cuenta ya está vinculada a una identidad");
        }
        byte[] identityPublicKey = decodeKey(request.identityPublicKey());
        byte[] devicePublicKey = decodeKey(request.deviceSigningPublicKey());
        List<IdentityEnrollmentChallenge> existingChallenges = entityManager.createQuery(
                        "FROM IdentityEnrollmentChallenge c WHERE c.userId = :userId",
                        IdentityEnrollmentChallenge.class)
                .setParameter("userId", user.id)
                .setLockMode(LockModeType.PESSIMISTIC_WRITE)
                .getResultList();
        for (IdentityEnrollmentChallenge oldChallenge : existingChallenges) {
            UUID oldIdentityId = oldChallenge.identityId;
            entityManager.remove(oldChallenge);
            entityManager.flush();
            Identity oldIdentity = entityManager.find(Identity.class, oldIdentityId, LockModeType.PESSIMISTIC_WRITE);
            if (oldIdentity != null && "PENDING".equals(oldIdentity.status)) {
                entityManager.remove(oldIdentity);
            }
        }
        entityManager.flush();
        require(identityIdentityKeyIsUnused(identityPublicKey), 409, "La clave de identidad ya está registrada");

        UUID challengeId = UUID.randomUUID();
        UUID identityId = UUID.randomUUID();
        UUID deviceId = UUID.randomUUID();
        UUID serverId = localServerId();
        byte[] nonce = new byte[32];
        new SecureRandom().nextBytes(nonce);
        Instant now = Instant.now();
        Identity identity = new Identity();
        identity.id = identityId;
        identity.publicKey = identityPublicKey;
        identity.fingerprint = IdentityCrypto.sha256(identityPublicKey);
        identity.status = "PENDING";
        identity.createdAt = now;
        identity.updatedAt = now;
        entityManager.persist(identity);
        entityManager.flush();

        IdentityDevice device = new IdentityDevice();
        device.id = deviceId;
        device.identityId = identityId;
        device.signingPublicKey = devicePublicKey;
        device.status = "PENDING";
        device.createdAt = now;
        entityManager.persist(device);
        // The challenge has a foreign key to this reserved device identifier.
        entityManager.flush();

        IdentityEnrollmentChallenge challenge = new IdentityEnrollmentChallenge();
        challenge.id = challengeId;
        challenge.userId = user.id;
        challenge.identityId = identityId;
        challenge.serverId = serverId;
        challenge.deviceId = deviceId;
        challenge.deviceSigningPublicKey = devicePublicKey;
        challenge.nonceHash = IdentityCrypto.sha256(nonce);
        challenge.expiresAt = now.plusSeconds(CHALLENGE_TTL_SECONDS);
        entityManager.persist(challenge);
        return new BootstrapChallenge(challengeId, identityId, deviceId,
                IdentityCrypto.identityRef(identityPublicKey),
                IdentityCrypto.encode(identityPublicKey), IdentityCrypto.encode(devicePublicKey),
                serverId, IdentityCrypto.encode(nonce),
                challenge.expiresAt.getEpochSecond());
    }

    @POST
    @Path("/bootstrap")
    @Transactional
    public Map<String, Object> bootstrap(@Context HttpHeaders headers, BootstrapRequest request) throws Exception {
        UserAccount user = authenticatedVerifiedUser(headers);
        require(request != null && request.challengeId() != null, 400, "Identificador de desafío requerido");
        IdentityEnrollmentChallenge challenge = entityManager.find(
                IdentityEnrollmentChallenge.class, request.challengeId(), LockModeType.PESSIMISTIC_WRITE);
        require(challenge != null && challenge.userId.equals(user.id), 404, "Desafío no encontrado");
        require(challenge.consumedAt == null && challenge.expiresAt.isAfter(Instant.now()),
                410, "El desafío expiró o ya fue utilizado");
        require(entityManager.find(UserIdentityLink.class, user.id) == null, 409,
                "La cuenta ya está vinculada a una identidad");

        byte[] nonce = decodeNonce(request.nonce());
        require(MessageDigest.isEqual(challenge.nonceHash, IdentityCrypto.sha256(nonce)),
                400, "Desafío inválido");
        byte[] identityPublicKey = decodeKey(request.identityPublicKey());
        byte[] devicePublicKey = decodeKey(request.deviceSigningPublicKey());
        byte[] encryptionPublicKey = decodeOptionalKey(request.deviceEncryptionPublicKey());
        UUID identityId = challenge.identityId;
        UUID deviceId = challenge.deviceId;
        Identity identity = entityManager.find(Identity.class, identityId, LockModeType.PESSIMISTIC_WRITE);
        require(identity != null && "PENDING".equals(identity.status), 409,
                "La identidad ya no está pendiente");
        require(MessageDigest.isEqual(identity.publicKey, identityPublicKey),
                400, "La clave pública no coincide con la clave del desafío");
        require(deviceId != null && challenge.deviceSigningPublicKey != null,
                400, "El desafío no contiene una clave de dispositivo válida");
        IdentityDevice device = entityManager.find(
                IdentityDevice.class, deviceId, LockModeType.PESSIMISTIC_WRITE);
        require(device != null && identityId.equals(device.identityId) && "PENDING".equals(device.status),
                409, "El dispositivo del desafío ya no está pendiente");
        require(MessageDigest.isEqual(challenge.deviceSigningPublicKey, devicePublicKey)
                        && MessageDigest.isEqual(device.signingPublicKey, devicePublicKey),
                400, "La clave pública del dispositivo no coincide con el desafío");
        require(deviceKeyIsUnused(identityId, devicePublicKey, deviceId), 409,
                "La clave de dispositivo ya está registrada");
        require(identityIdentityKeyIsUnused(identityPublicKey, identityId), 409,
                "La clave de identidad ya está registrada");
        byte[] message = IdentityCrypto.identityBootstrapMessage(
                user.id,
                identityId.toString(),
                challenge.id.toString(),
                request.nonce(),
                IdentityCrypto.encode(identityPublicKey),
                IdentityCrypto.encode(devicePublicKey),
                deviceId.toString(),
                optionalEncoded(encryptionPublicKey),
                challenge.serverId.toString(),
                challenge.expiresAt.getEpochSecond());
        require(IdentityCrypto.verify(identityPublicKey, message,
                        decodeSignature(request.identityProof())),
                401, "Prueba de posesión de identidad inválida");
        require(IdentityCrypto.verify(devicePublicKey, message,
                        decodeSignature(request.deviceProof())),
                401, "Prueba de posesión del dispositivo inválida");

        identity.displayName = boundedText(request.displayName(), 80);
        identity.status = "ACTIVE";
        identity.updatedAt = Instant.now();

        UserIdentityLink link = new UserIdentityLink();
        link.userId = user.id;
        link.identityId = identityId;
        link.linkedAt = Instant.now();
        entityManager.persist(link);

        IdentityEmail email = new IdentityEmail();
        email.id = UUID.randomUUID();
        email.identityId = identityId;
        email.email = user.email;
        email.normalizedEmail = user.email.trim().toLowerCase(java.util.Locale.ROOT);
        email.primary = true;
        email.verifiedAt = email.addedAt = Instant.now();
        entityManager.persist(email);

        device.encryptionPublicKey = encryptionPublicKey;
        device.name = boundedText(request.deviceName(), 120);
        device.type = deviceType(request.deviceType());
        device.status = "ACTIVE";
        device.authorizedAt = Instant.now();

        challenge.consumedAt = Instant.now();
        entityManager.merge(challenge);
        entityManager.flush();
        String accessToken = auth.bindCurrentSessionToDevice(
                authControllerSupport.tokenFrom(headers), user, identityId, device.id);
        return Map.of(
                "identityId", identityId,
                "identityRef", IdentityCrypto.identityRef(identityPublicKey),
                "deviceId", device.id,
                "status", device.status,
                "accessToken", accessToken);
    }

    @POST
    @Path("/devices/requests")
    @Transactional
    public DeviceChallenge requestDevice(@Context HttpHeaders headers, DeviceRequest request) throws Exception {
        Identity identity = identityFor(authenticatedVerifiedUser(headers));
        require(request != null, 400, "Solicitud incompleta");
        byte[] signingKey = decodeKey(request.deviceSigningPublicKey());
        byte[] encryptionKey = decodeOptionalKey(request.deviceEncryptionPublicKey());
        require(deviceKeyIsUnused(identity.id, signingKey), 409, "La clave de dispositivo ya está registrada");
        byte[] nonce = new byte[32];
        new SecureRandom().nextBytes(nonce);

        DeviceAuthorizationRequest authorization = new DeviceAuthorizationRequest();
        authorization.id = UUID.randomUUID();
        authorization.identityId = identity.id;
        authorization.requestingSigningPublicKey = signingKey;
        authorization.requestingEncryptionPublicKey = encryptionKey;
        authorization.deviceName = boundedText(request.deviceName(), 120);
        authorization.deviceType = deviceType(request.deviceType());
        authorization.challengeNonce = nonce;
        authorization.challengeHash = IdentityCrypto.sha256(nonce);
        authorization.createdAt = Instant.now();
        authorization.expiresAt = authorization.createdAt.plusSeconds(CHALLENGE_TTL_SECONDS);
        entityManager.persist(authorization);

        IdentityDevice device = new IdentityDevice();
        device.id = authorization.id;
        device.identityId = identity.id;
        device.signingPublicKey = signingKey;
        device.encryptionPublicKey = encryptionKey;
        device.name = authorization.deviceName;
        device.type = authorization.deviceType;
        device.status = "PENDING";
        device.createdAt = authorization.createdAt;
        entityManager.persist(device);
        return new DeviceChallenge(authorization.id, IdentityCrypto.encode(nonce),
                authorization.expiresAt.getEpochSecond());
    }

    @POST
    @Path("/devices/requests/{requestId}/proof")
    @Transactional
    public Response proveDeviceRequest(@Context HttpHeaders headers,
                                       @PathParam("requestId") UUID requestId,
                                       DeviceProofRequest request) throws Exception {
        Identity identity = identityFor(authenticatedVerifiedUser(headers));
        DeviceAuthorizationRequest pending = entityManager.find(DeviceAuthorizationRequest.class, requestId);
        require(pending != null && pending.identityId.equals(identity.id), 404, "Solicitud no encontrada");
        require(request != null, 400, "Solicitud incompleta");
        require(pending.challengeNonce != null && pending.challengeHash != null, 410,
                "La solicitud debe crearse nuevamente");
        require(pending.consumedAt == null && pending.requesterProof == null
                        && pending.expiresAt.isAfter(Instant.now()),
                410, "La solicitud expiró o ya fue utilizada");
        String message = deviceMessage("JCHAT_DEVICE_REQUEST_V1", identity.id, pending,
                IdentityCrypto.encode(pending.challengeNonce));
        byte[] proof = decodeSignature(request.requesterProof());
        require(IdentityCrypto.verify(pending.requestingSigningPublicKey, IdentityCrypto.message(message), proof),
                401, "Prueba de posesión del dispositivo solicitante inválida");
        pending.requesterProof = proof;
        entityManager.merge(pending);
        return Response.noContent().build();
    }

    @GET
    @Path("/devices/requests")
    @Transactional
    public Map<String, Object> pendingDeviceRequests(@Context HttpHeaders headers) {
        Identity identity = identityFor(authenticatedVerifiedUser(headers));
        List<DeviceAuthorizationRequest> expired = entityManager.createQuery(
                        "FROM DeviceAuthorizationRequest r WHERE r.identityId = :identityId "
                                + "AND r.consumedAt IS NULL AND r.expiresAt <= :now",
                        DeviceAuthorizationRequest.class)
                .setParameter("identityId", identity.id)
                .setParameter("now", Instant.now())
                .getResultList();
        for (DeviceAuthorizationRequest request : expired) {
            request.consumedAt = Instant.now();
            IdentityDevice device = entityManager.find(IdentityDevice.class, request.id);
            if (device != null && "PENDING".equals(device.status)) {
                device.status = "EXPIRED";
                entityManager.merge(device);
            }
        }
        List<Map<String, Object>> requests = entityManager.createQuery(
                        "FROM DeviceAuthorizationRequest r WHERE r.identityId = :identityId "
                                + "AND r.consumedAt IS NULL AND r.expiresAt > :now ORDER BY r.createdAt",
                        DeviceAuthorizationRequest.class)
                .setParameter("identityId", identity.id)
                .setParameter("now", Instant.now())
                .getResultList()
                .stream()
                .filter(pending -> pending.requesterProof != null)
                .map(pending -> Map.<String, Object>of(
                        "requestId", pending.id,
                        "nonce", IdentityCrypto.encode(pending.challengeNonce),
                        "deviceSigningPublicKey", IdentityCrypto.encode(pending.requestingSigningPublicKey),
                        "deviceEncryptionPublicKey", optionalEncoded(pending.requestingEncryptionPublicKey),
                        "deviceName", pending.deviceName == null ? "" : pending.deviceName,
                        "deviceType", pending.deviceType,
                        "requesterProof", IdentityCrypto.encode(pending.requesterProof),
                        "expiresAt", pending.expiresAt.getEpochSecond()))
                .toList();
        return Map.of("requests", requests);
    }

    @POST
    @Path("/devices/requests/{requestId}/approve")
    @Transactional
    public Map<String, Object> approveDevice(@Context HttpHeaders headers,
                                              @PathParam("requestId") UUID requestId,
                                              ApproveDeviceRequest request) throws Exception {
        UserAccount user = authenticatedVerifiedUser(headers);
        Identity identity = identityFor(user);
        DeviceAuthorizationRequest pending = entityManager.find(DeviceAuthorizationRequest.class, requestId);
        require(pending != null && pending.identityId.equals(identity.id), 404, "Solicitud no encontrada");
        require(request != null && request.approvingDeviceId() != null,
                400, "Se requiere un dispositivo aprobador");
        require(pending.challengeNonce != null && pending.challengeHash != null, 410,
                "La solicitud debe crearse nuevamente");
        require(pending.consumedAt == null && pending.requesterProof != null
                        && pending.expiresAt.isAfter(Instant.now()),
                410, "La solicitud expiró o ya fue utilizada");

        require(MessageDigest.isEqual(pending.challengeHash, IdentityCrypto.sha256(pending.challengeNonce)),
                400, "Desafío inválido");

        IdentityDevice approver = entityManager.find(IdentityDevice.class, request.approvingDeviceId());
        require(approver != null && approver.identityId.equals(identity.id)
                        && "ACTIVE".equals(approver.status),
                403, "El dispositivo aprobador no está autorizado");
        String approvalMessage = deviceMessage("JCHAT_DEVICE_APPROVAL_V1", identity.id, pending,
                IdentityCrypto.encode(pending.challengeNonce));
        require(IdentityCrypto.verify(approver.signingPublicKey, IdentityCrypto.message(approvalMessage),
                        decodeSignature(request.approvalSignature())),
                401, "Firma de autorización inválida");

        IdentityDevice device = entityManager.find(IdentityDevice.class, pending.id);
        require(device != null && device.identityId.equals(identity.id) && "PENDING".equals(device.status),
                409, "El dispositivo ya no está pendiente");
        device.status = "ACTIVE";
        device.authorizedByDeviceId = approver.id;
        device.authorizedAt = Instant.now();
        pending.approvedByDeviceId = approver.id;
        pending.approvedAt = pending.consumedAt = Instant.now();
        entityManager.merge(pending);
        entityManager.merge(device);
        return Map.of("identityId", identity.id, "deviceId", device.id, "status", device.status);
    }

    @GET
    @Path("/devices")
    @Transactional
    public List<Map<String, Object>> devices(@Context HttpHeaders headers) {
        Identity identity = identityFor(authenticatedVerifiedUser(headers));
        return entityManager.createQuery(
                        "FROM IdentityDevice d WHERE d.identityId = :identityId ORDER BY d.createdAt",
                        IdentityDevice.class)
                .setParameter("identityId", identity.id)
                .getResultList()
                .stream()
                .map(device -> Map.<String, Object>of(
                        "deviceId", device.id,
                        "signingPublicKey", IdentityCrypto.encode(device.signingPublicKey),
                        "name", device.name == null ? "" : device.name,
                        "type", device.type,
                        "status", device.status,
                        "createdAt", device.createdAt.toString(),
                        "authorizedAt", device.authorizedAt == null ? "" : device.authorizedAt.toString()))
                .toList();
    }

    @GET
    @Path("/devices/authorized")
    @Transactional
    public Map<String, Object> authorizedDevices(@Context HttpHeaders headers) {
        return Map.of("devices", devices(headers));
    }

    @POST
    @Path("/devices/web/register/request")
    @Transactional
    public Map<String, Object> requestWebDevice(@Context HttpHeaders headers,
                                                WebDeviceRegistrationRequest request) throws Exception {
        AuthService.AuthenticationResult authentication = authenticatedSession(headers);
        UserAccount user = authentication.user();
        AuthSession session = authentication.session();
        require("WEB".equals(session.deviceType), 403,
                "El dispositivo Web requiere una sesión web autenticada");
        Identity identity = identityFor(user);

        if (session.deviceId != null) {
            IdentityDevice existing = entityManager.find(IdentityDevice.class, session.deviceId);
            require(existing != null && existing.identityId.equals(identity.id)
                            && identity.id.equals(session.identityId)
                            && "ACTIVE".equals(existing.status) && "WEB".equals(existing.type),
                    403, "La sesión está vinculada a un dispositivo diferente");
            require(request != null && request.signingPublicKey() != null,
                    400, "Clave pública de dispositivo requerida");
            byte[] signingKey = decodeKey(request.signingPublicKey());
            require(MessageDigest.isEqual(existing.signingPublicKey, signingKey),
                    409, "La clave de dispositivo no coincide con la sesión");
            return Map.of(
                    "registered", true,
                    "deviceId", existing.id,
                    "challengeId", "",
                    "nonce", "",
                    "expiresAt", 0,
                    "userId", user.id,
                    "identityId", identity.id,
                    "sessionId", session.id,
                    "serverId", localServerId());
        }

        require(session.identityId == null || identity.id.equals(session.identityId),
                403, "La sesión está vinculada a una identidad diferente");
        require(request != null && request.signingPublicKey() != null,
                400, "Clave pública de dispositivo requerida");
        byte[] signingKey = decodeKey(request.signingPublicKey());
        List<IdentityDevice> matchingDevices = entityManager.createQuery(
                        "SELECT d FROM IdentityDevice d WHERE d.identityId = :identityId "
                                + "AND d.signingPublicKey = :key",
                        IdentityDevice.class)
                .setParameter("identityId", identity.id)
                .setParameter("key", signingKey)
                .setLockMode(LockModeType.PESSIMISTIC_WRITE)
                .getResultList();
        if (!matchingDevices.isEmpty()) {
            IdentityDevice existing = matchingDevices.get(0);
            require("WEB".equals(existing.type), 409,
                    "Esta clave ya pertenece a otro tipo de dispositivo.");
            if ("ACTIVE".equals(existing.status)) {
                return createWebDeviceChallenge(user, identity, session, existing);
            }
            require("PENDING".equals(existing.status), 409,
                    "El dispositivo Web está revocado y no se puede reutilizar.");
            IdentityOperationChallenge pendingChallenge = entityManager.createQuery(
                            "SELECT c FROM IdentityOperationChallenge c "
                                    + "WHERE c.deviceId = :deviceId AND c.identityId = :identityId "
                                    + "AND c.sessionId = :sessionId AND c.operation = :operation "
                                    + "AND c.consumedAt IS NULL ORDER BY c.createdAt DESC",
                            IdentityOperationChallenge.class)
                    .setParameter("deviceId", existing.id)
                    .setParameter("identityId", identity.id)
                    .setParameter("sessionId", session.id)
                    .setParameter("operation", "REGISTER_WEB_DEVICE")
                    .setMaxResults(1)
                    .getResultStream()
                    .findFirst()
                    .orElse(null);
            if (pendingChallenge != null && pendingChallenge.expiresAt.isAfter(Instant.now())) {
                return webDeviceChallengeResponse(
                        user, identity, session, existing, pendingChallenge);
            }
            return createWebDeviceChallenge(user, identity, session, existing);
        }

        UUID deviceId = UUID.randomUUID();
        Instant now = Instant.now();

        IdentityDevice device = new IdentityDevice();
        device.id = deviceId;
        device.identityId = identity.id;
        device.signingPublicKey = signingKey;
        device.name = boundedText(request.deviceName(), 120);
        device.type = "WEB";
        device.status = "PENDING";
        device.createdAt = now;
        entityManager.persist(device);
        // The challenge has a foreign key to the newly reserved device.
        entityManager.flush();

        return createWebDeviceChallenge(user, identity, session, device);
    }

    private Map<String, Object> createWebDeviceChallenge(
            UserAccount user,
            Identity identity,
            AuthSession session,
            IdentityDevice device
    ) throws Exception {
        UUID serverId = localServerId();
        byte[] nonce = new byte[32];
        new SecureRandom().nextBytes(nonce);
        Instant now = Instant.now();
        Instant expiresAt = now.plusSeconds(CHALLENGE_TTL_SECONDS);
        IdentityOperationChallenge challenge = new IdentityOperationChallenge();
        challenge.id = UUID.randomUUID();
        challenge.userId = user.id;
        challenge.identityId = identity.id;
        challenge.sessionId = session.id;
        challenge.operation = "REGISTER_WEB_DEVICE";
        challenge.deviceId = device.id;
        challenge.serverId = serverId;
        challenge.nonceHash = IdentityCrypto.sha256(nonce);
        challenge.nonce = nonce;
        challenge.createdAt = now;
        challenge.expiresAt = expiresAt;
        entityManager.persist(challenge);

        return webDeviceChallengeResponse(user, identity, session, device, challenge);
    }

    private Map<String, Object> webDeviceChallengeResponse(
            UserAccount user,
            Identity identity,
            AuthSession session,
            IdentityDevice device,
            IdentityOperationChallenge challenge
    ) {
        return Map.of(
                "registered", false,
                "deviceId", device.id,
                "challengeId", challenge.id,
                "nonce", IdentityCrypto.encode(challenge.nonce),
                "expiresAt", challenge.expiresAt.getEpochSecond(),
                "userId", user.id,
                "identityId", identity.id,
                "sessionId", session.id,
                "serverId", challenge.serverId);
    }

    @POST
    @Path("/devices/web/register/confirm")
    @Transactional
    public Response confirmWebDevice(@Context HttpHeaders headers,
                                     WebDeviceRegistrationConfirmation confirmation) throws Exception {
        AuthService.AuthenticationResult authentication = authenticatedSession(headers);
        UserAccount user = authentication.user();
        AuthSession session = authentication.session();
        require("WEB".equals(session.deviceType), 403,
                "El dispositivo Web requiere una sesión web autenticada");
        require(confirmation != null && confirmation.challengeId() != null
                        && confirmation.signature() != null,
                400, "Confirmación de dispositivo incompleta");

        IdentityOperationChallenge challenge = entityManager.find(
                IdentityOperationChallenge.class,
                confirmation.challengeId(),
                LockModeType.PESSIMISTIC_WRITE);
        require(challenge != null
                        && challenge.userId.equals(user.id)
                        && "REGISTER_WEB_DEVICE".equals(challenge.operation)
                        && challenge.sessionId.equals(session.id),
                404, "Desafío de dispositivo no encontrado");
        require(challenge.consumedAt == null
                        && challenge.expiresAt.isAfter(Instant.now()),
                410, "El desafío expiró o ya fue utilizado");

        Identity identity = entityManager.find(Identity.class, challenge.identityId);
        require(identity != null && "ACTIVE".equals(identity.status),
                403, "La identidad no está activa");
        IdentityDevice device = entityManager.find(
                IdentityDevice.class,
                challenge.deviceId,
                LockModeType.PESSIMISTIC_WRITE);
        require(device != null
                        && device.identityId.equals(identity.id)
                        && ("PENDING".equals(device.status) || "ACTIVE".equals(device.status))
                        && "WEB".equals(device.type),
                409, "El dispositivo ya no está disponible para vincularse.");
        require(MessageDigest.isEqual(challenge.nonceHash,
                        IdentityCrypto.sha256(challenge.nonce)),
                400, "Desafío inválido");

        byte[] proof = decodeSignature(confirmation.signature());
        byte[] message = IdentityCrypto.webDeviceRegistrationMessage(
                user.id,
                identity.id.toString(),
                session.id,
                challenge.id.toString(),
                device.id.toString(),
                challenge.serverId.toString(),
                challenge.expiresAt.getEpochSecond(),
                IdentityCrypto.encode(challenge.nonce),
                IdentityCrypto.encode(device.signingPublicKey));
        require(IdentityCrypto.verify(device.signingPublicKey,
                        message,
                        proof),
                401, "Prueba de posesión del dispositivo Web inválida");

        if ("PENDING".equals(device.status)) {
            device.status = "ACTIVE";
            device.authorizedAt = Instant.now();
            entityManager.merge(device);
        }
        challenge.consumedAt = Instant.now();
        entityManager.merge(challenge);
        String accessToken = auth.bindCurrentSessionToDevice(
                authControllerSupport.tokenFrom(headers),
                user,
                identity.id,
                device.id);
        entityManager.flush();
        return Response.ok(Map.of(
                        "success", true,
                        "deviceId", device.id,
                        "status", "ACTIVE"))
                .header("Set-Cookie", authControllerSupport.authCookie(
                        accessToken,
                        AuthControllerSupport.TOKEN_TTL_SECONDS))
                .build();
    }

    @POST
    @Path("/realtime/authorization")
    @Consumes(MediaType.APPLICATION_JSON)
    public Response realtimeAuthorization(
            @Context HttpHeaders headers,
            RealtimeAuthorizationRequest request) {
        String authorization = headers.getHeaderString(HttpHeaders.AUTHORIZATION);
        if (realtimeAdminToken.isEmpty()
                || authorization == null
                || !authorization.regionMatches(true, 0, "Bearer ", 0, 7)
                || !constantTimeEquals(authorization.substring(7).trim(), realtimeAdminToken.get())) {
            return authorizationResult(403, "administrative_authentication_failed");
        }
        if (request == null
                || request.identityId() == null
                || request.deviceId() == null
                || request.sessionId() == null
                || request.sessionId().isBlank()
                || request.deviceSigningPublicKey() == null
                || request.deviceSigningPublicKey().isBlank()) {
            return authorizationResult(400, "invalid_request");
        }

        Identity identity = entityManager.find(Identity.class, request.identityId());
        IdentityDevice device = entityManager.find(IdentityDevice.class, request.deviceId());
        AuthSession session = entityManager.find(AuthSession.class, request.sessionId());
        if (identity == null) {
            return authorizationResult(404, "identity_not_found");
        }
        if (!"ACTIVE".equals(identity.status)) {
            return authorizationResult(403, "identity_revoked");
        }
        if (device == null) {
            return authorizationResult(404, "device_not_found");
        }
        if (!request.identityId().equals(device.identityId)) {
            return authorizationResult(403, "device_identity_mismatch");
        }
        if ("REVOKED".equals(device.status)) {
            return authorizationResult(403, "device_revoked");
        }
        if (!"ACTIVE".equals(device.status)) {
            return authorizationResult(403, "device_inactive");
        }
        try {
            byte[] requestedSigningKey = IdentityCrypto.decodeKey(request.deviceSigningPublicKey());
            if (!MessageDigest.isEqual(device.signingPublicKey, requestedSigningKey)) {
                return authorizationResult(403, "device_signing_key_mismatch");
            }
        } catch (IllegalArgumentException exception) {
            return authorizationResult(400, "invalid_device_signing_key");
        }
        if (session == null) {
            return authorizationResult(404, "session_not_found");
        }
        if (session.revoked) {
            return authorizationResult(403, "session_revoked");
        }
        if (session.identityId == null || session.deviceId == null
                || !session.identityId.equals(request.identityId())
                || !session.deviceId.equals(request.deviceId())) {
            return authorizationResult(403, "session_device_mismatch");
        }
        if (!session.expiresAt.isAfter(LocalDateTime.now())) {
            return authorizationResult(403, "session_expired");
        }
        return Response.ok(Map.of("authorized", true, "reason", "authorized")).build();
    }

    private static Response authorizationResult(int status, String reason) {
        return Response.status(status).entity(Map.of("authorized", false, "reason", reason)).build();
    }

    public record RealtimeAuthorizationRequest(
            @JsonProperty("identity_id") @JsonAlias("identityId") UUID identityId,
            @JsonProperty("device_id") @JsonAlias("deviceId") UUID deviceId,
            @JsonProperty("session_id") @JsonAlias("sessionId") String sessionId,
            @JsonProperty("device_signing_public_key")
            @JsonAlias("deviceSigningPublicKey") String deviceSigningPublicKey) {
    }

    private static boolean constantTimeEquals(String left, String right) {
        if (left == null || right == null || left.length() != right.length()) return false;
        int mismatch = 0;
        for (int i = 0; i < left.length(); i++) {
            mismatch |= left.charAt(i) ^ right.charAt(i);
        }
        return mismatch == 0;
    }

    @POST
    @Path("/devices/{deviceId}/realtime-token")
    @Consumes(MediaType.APPLICATION_JSON)
    @Transactional
    public Map<String, Object> realtimeToken(@Context HttpHeaders headers,
                                             @PathParam("deviceId") UUID deviceId,
                                             RealtimeTokenRequest request) throws Exception {
        require(request != null, 400, "Solicitud JSON requerida");
        UserAccount user = authenticatedVerifiedUser(headers);
        Identity identity = identityFor(user);
        IdentityDevice device = entityManager.find(IdentityDevice.class, deviceId);
        require(device != null && device.identityId.equals(identity.id)
                        && "ACTIVE".equals(device.status),
                403, "El dispositivo no está autorizado");
        AuthSession session = auth.currentSession(authControllerSupport.tokenFrom(headers))
                .orElseThrow(() -> error(401, "Autenticación requerida"));
        if ("WEB".equals(device.type)) {
            require(session.deviceId != null && session.deviceId.equals(deviceId),
                    403, "El token Realtime no corresponde al dispositivo Web de la sesión");
        } else if (session.deviceId != null) {
            require(session.deviceId.equals(deviceId),
                    403, "El token Realtime no corresponde al dispositivo de la sesión");
        }
        RealtimeJwtService.IssuedToken token = realtimeJwtService.issue(
                identity.id,
                device.id,
                user.id,
                user.username,
                IdentityCrypto.identityRef(identity.publicKey),
                device.signingPublicKey,
                device.name,
                device.type,
                session.id,
                auth.rolesFor(user.id));
        return Map.of(
                "accessToken", token.token(),
                "tokenType", "Bearer",
                "expiresAt", token.expiresAt(),
                "identityId", identity.id,
                "deviceId", device.id,
                "identityRef", IdentityCrypto.identityRef(identity.publicKey),
                "sessionId", session.id);
    }

    @DELETE
    @Path("/devices/{deviceId}")
    @Transactional
    public Response revokeDevice(@Context HttpHeaders headers, @PathParam("deviceId") UUID deviceId) {
        Identity identity = identityFor(authenticatedVerifiedUser(headers));
        IdentityDevice device = entityManager.find(IdentityDevice.class, deviceId);
        require(device != null && device.identityId.equals(identity.id), 404, "Dispositivo no encontrado");
        if (!"REVOKED".equals(device.status)) {
            long activeDevices = entityManager.createQuery(
                            "SELECT COUNT(d) FROM IdentityDevice d WHERE d.identityId = :identityId "
                                    + "AND d.status = 'ACTIVE'",
                            Long.class)
                    .setParameter("identityId", identity.id)
                    .getSingleResult();
            require(activeDevices > 1, 409, "No se puede revocar el último dispositivo autorizado");
            device.status = "REVOKED";
            device.revokedAt = Instant.now();
            entityManager.merge(device);
            auth.revokeSessionsForDevice(authenticatedVerifiedUser(headers).id, deviceId);
            realtimeRevocationService.disconnect(identity.id, deviceId);
        }
        return Response.noContent().build();
    }

    private UserAccount authenticatedVerifiedUser(HttpHeaders headers) {
        UserAccount user = authenticatedSession(headers).user();
        require(user.emailVerified, 403, "Verifica el correo antes de administrar una identidad");
        return user;
    }

    private AuthService.AuthenticationResult authenticatedSession(HttpHeaders headers) {
        String token = authControllerSupport.tokenFrom(headers);
        AuthService.AuthenticationResult authentication = auth.authenticateSession(token);
        if (!authentication.authenticated()) {
            if (token == null || token.isBlank()) {
                LOG.warnf("Identity API authentication rejected: reason=%s", authentication.failureReason());
            }
            throw error(401, "Autenticación requerida");
        }
        return authentication;
    }

    private Identity identityFor(UserAccount user) {
        UserIdentityLink link = entityManager.find(UserIdentityLink.class, user.id);
        require(link != null, 409, "La cuenta todavía no tiene una identidad vinculada");
        Identity identity = entityManager.find(Identity.class, link.identityId);
        require(identity != null && "ACTIVE".equals(identity.status), 403, "La identidad no está activa");
        return identity;
    }

    private boolean identityIdentityKeyIsUnused(byte[] publicKey) throws Exception {
        return entityManager.createQuery(
                        "SELECT COUNT(i) FROM Identity i WHERE i.publicKey = :key OR i.fingerprint = :fingerprint",
                        Long.class)
                .setParameter("key", publicKey)
                .setParameter("fingerprint", IdentityCrypto.sha256(publicKey))
                .getSingleResult() == 0;
    }

    private boolean identityIdentityKeyIsUnused(byte[] publicKey, UUID excludedIdentityId) throws Exception {
        return entityManager.createQuery(
                        "SELECT COUNT(i) FROM Identity i WHERE (i.publicKey = :key OR i.fingerprint = :fingerprint) "
                                + "AND i.id <> :identityId",
                        Long.class)
                .setParameter("key", publicKey)
                .setParameter("fingerprint", IdentityCrypto.sha256(publicKey))
                .setParameter("identityId", excludedIdentityId)
                .getSingleResult() == 0;
    }

    private boolean deviceKeyIsUnused(UUID identityId, byte[] publicKey) {
        return entityManager.createQuery(
                        "SELECT COUNT(d) FROM IdentityDevice d WHERE d.identityId = :identityId "
                                + "AND d.signingPublicKey = :key",
                        Long.class)
                .setParameter("identityId", identityId)
                .setParameter("key", publicKey)
                .getSingleResult() == 0;
    }

    private boolean deviceKeyIsUnused(UUID identityId, byte[] publicKey, UUID excludedDeviceId) {
        return entityManager.createQuery(
                        "SELECT COUNT(d) FROM IdentityDevice d WHERE d.identityId = :identityId "
                                + "AND d.signingPublicKey = :key AND d.id <> :deviceId",
                        Long.class)
                .setParameter("identityId", identityId)
                .setParameter("key", publicKey)
                .setParameter("deviceId", excludedDeviceId)
                .getSingleResult() == 0;
    }

    private static byte[] decodeKey(String encoded) {
        try {
            return IdentityCrypto.decodeKey(encoded);
        } catch (IllegalArgumentException e) {
            throw error(400, "Clave pública Ed25519 inválida");
        }
    }

    private static byte[] decodeSignature(String encoded) {
        try {
            return IdentityCrypto.decodeSignature(encoded);
        } catch (IllegalArgumentException e) {
            throw error(400, "Firma Ed25519 inválida");
        }
    }

    private static byte[] decodeNonce(String encoded) {
        try {
            return IdentityCrypto.decodeNonce(encoded);
        } catch (IllegalArgumentException e) {
            throw error(400, "Desafío inválido");
        }
    }

    private static String deviceMessage(String domain, UUID identityId,
                                         DeviceAuthorizationRequest request, String nonce) {
        return domain + "\n" + identityId + "\n" + request.id + "\n" + nonce + "\n"
                + IdentityCrypto.encode(request.requestingSigningPublicKey) + "\n"
                + optionalEncoded(request.requestingEncryptionPublicKey) + "\n"
                + (request.deviceName == null ? "" : request.deviceName) + "\n" + request.deviceType;
    }

    UUID localServerId() {
        List<?> ids = entityManager.createNativeQuery(
                        "SELECT servidor_id FROM public.servidor_instancia WHERE instancia_unica = TRUE")
                .getResultList();
        if (ids.size() != 1) {
            throw error(503, "Debe existir exactamente una instancia principal del servidor");
        }
        return UUID.fromString(ids.get(0).toString());
    }

    private static byte[] decodeOptionalKey(String encoded) {
        if (encoded == null || encoded.isBlank()) {
            return null;
        }
        return decodeKey(encoded);
    }

    private static String optionalEncoded(String encoded) {
        return encoded == null ? "" : encoded;
    }

    private static String optionalEncoded(byte[] encoded) {
        return encoded == null ? "" : IdentityCrypto.encode(encoded);
    }

    private static String boundedText(String value, int maxLength) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        require(trimmed.length() <= maxLength, 400, "Texto demasiado largo");
        require(trimmed.matches("[\\p{L}\\p{N} ._()\\-]+"), 400, "Texto contiene caracteres no permitidos");
        return trimmed;
    }

    private static String deviceType(String type) {
        String normalized = type == null || type.isBlank() ? "UNKNOWN" : type.toUpperCase(java.util.Locale.ROOT);
        require(DEVICE_TYPES.contains(normalized), 400, "Tipo de dispositivo inválido");
        return normalized;
    }

    private static void require(boolean condition, int status, String message) {
        if (!condition) {
            throw error(status, message);
        }
    }

    private static WebApplicationException error(int status, String message) {
        return new WebApplicationException(Response.status(status)
                .entity(Map.of("success", false, "message", message))
                .type(MediaType.APPLICATION_JSON)
                .build());
    }

    public record BootstrapChallengeRequest(String identityPublicKey, String deviceSigningPublicKey) {
    }

    public record BootstrapChallenge(
            UUID challengeId,
            UUID identityId,
            UUID deviceId,
            String identityRef,
            String identityPublicKey,
            String deviceSigningPublicKey,
            UUID serverId,
            String nonce,
            long expiresAt) {
    }

    public record BootstrapRequest(UUID challengeId, String nonce, String identityPublicKey,
                                   String identityProof, String deviceSigningPublicKey, String deviceProof,
                                   String deviceEncryptionPublicKey, String displayName,
                                   String deviceName, String deviceType) {
    }

    public record DeviceRequest(String deviceSigningPublicKey, String deviceEncryptionPublicKey,
                                String deviceName, String deviceType) {
    }

    public record DeviceChallenge(UUID requestId, String nonce, long expiresAt) {
    }

    public record RealtimeTokenRequest() {
    }

    public record WebDeviceRegistrationRequest(String signingPublicKey, String deviceName) {
    }

    public record WebDeviceRegistrationConfirmation(UUID challengeId, String signature) {
    }

    public record DeviceProofRequest(String requesterProof) {
    }

    public record ApproveDeviceRequest(UUID approvingDeviceId, String approvalSignature) {
    }
}
