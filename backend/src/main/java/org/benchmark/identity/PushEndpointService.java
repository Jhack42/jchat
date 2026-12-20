package org.benchmark.identity;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import org.benchmark.auth.AuthSession;
import org.benchmark.auth.UserAccount;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@ApplicationScoped
public class PushEndpointService {
    @Inject
    EntityManager entityManager;

    @Inject
    PushTokenCipher cipher;

    @Transactional
    public void register(UserAccount user, AuthSession session, String token) {
        requireAuthorizedSession(user, session);
        String normalized = token == null ? "" : token.trim();
        if (normalized.isEmpty() || normalized.length() > 4096) {
            throw new IllegalArgumentException("Token FCM inválido.");
        }
        Instant now = Instant.now();
        PushEndpoint endpoint = entityManager.createQuery(
                        "FROM PushEndpoint p WHERE p.deviceId = :deviceId AND p.provider = 'FCM'",
                        PushEndpoint.class)
                .setParameter("deviceId", session.deviceId)
                .getResultStream()
                .findFirst()
                .orElseGet(() -> {
                    PushEndpoint created = new PushEndpoint();
                    created.id = UUID.randomUUID();
                    created.deviceId = session.deviceId;
                    created.provider = "FCM";
                    created.createdAt = now;
                    return created;
                });
        endpoint.encryptedToken = cipher.encrypt(normalized);
        endpoint.updatedAt = now;
        endpoint.revokedAt = null;
        entityManager.merge(endpoint);
    }

    @Transactional
    public void revoke(UserAccount user, AuthSession session) {
        requireAuthorizedSession(user, session);
        entityManager.createQuery(
                        "UPDATE PushEndpoint p SET p.revokedAt = :now, p.updatedAt = :now "
                                + "WHERE p.deviceId = :deviceId AND p.provider = 'FCM' "
                                + "AND p.revokedAt IS NULL")
                .setParameter("now", Instant.now())
                .setParameter("deviceId", session.deviceId)
                .executeUpdate();
    }

    @Transactional
    public List<PushEndpoint> activeFor(UUID identityId, UUID deviceId) {
        return entityManager.createQuery(
                        "FROM PushEndpoint p WHERE p.provider = 'FCM' AND p.revokedAt IS NULL "
                                + "AND p.deviceId = :deviceId "
                                + "AND EXISTS (FROM IdentityDevice d WHERE d.id = p.deviceId "
                                + "AND d.identityId = :identityId AND d.status = 'ACTIVE')",
                        PushEndpoint.class)
                .setParameter("identityId", identityId)
                .setParameter("deviceId", deviceId)
                .getResultList();
    }

    @Transactional
    public List<UUID> activeDeviceIdsFor(UUID identityId, UUID deviceId) {
        var query = entityManager.createQuery(
                        "SELECT DISTINCT p.deviceId FROM PushEndpoint p "
                                + "WHERE p.provider = 'FCM' AND p.revokedAt IS NULL "
                                + "AND EXISTS (FROM IdentityDevice d WHERE d.id = p.deviceId "
                                + "AND d.identityId = :identityId AND d.status = 'ACTIVE') "
                                + "AND (:deviceId IS NULL OR p.deviceId = :deviceId)",
                        UUID.class)
                .setParameter("identityId", identityId)
                .setParameter("deviceId", deviceId)
                .setMaxResults(64);
        return query.getResultList();
    }

    @Transactional
    public void revokeInvalid(PushEndpoint endpoint) {
        endpoint.revokedAt = Instant.now();
        endpoint.updatedAt = endpoint.revokedAt;
        entityManager.merge(endpoint);
    }

    private void requireAuthorizedSession(UserAccount user, AuthSession session) {
        if (session.deviceId == null || session.identityId == null
                || !session.userId.equals(user.id)) {
            throw new IllegalArgumentException("La sesión no está vinculada a un dispositivo.");
        }
        IdentityDevice device = entityManager.find(IdentityDevice.class, session.deviceId);
        if (device == null || !device.identityId.equals(session.identityId)
                || !"ACTIVE".equals(device.status)) {
            throw new IllegalArgumentException("El dispositivo no está autorizado.");
        }
    }
}
