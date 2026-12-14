package org.benchmark.identity;

import jakarta.ws.rs.WebApplicationException;
import org.benchmark.auth.AuthSession;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class IdentityRecoveryResourceTest {
    private final IdentityRecoveryResource resource = new IdentityRecoveryResource();

    @Test
    void acceptsAnUnconsumedChallengeForItsBoundSessionAndDevice() {
        AuthSession session = session("session-1", UUID.randomUUID(), UUID.randomUUID());
        IdentityOperationChallenge challenge = challenge(session, Instant.now().plusSeconds(60));

        assertDoesNotThrow(() -> resource.validateChallenge(challenge, session));
    }

    @Test
    void rejectsExpiredAndConsumedChallenges() {
        AuthSession session = session("session-1", UUID.randomUUID(), UUID.randomUUID());
        IdentityOperationChallenge expired = challenge(session, Instant.now().minusSeconds(1));
        IdentityOperationChallenge consumed = challenge(session, Instant.now().plusSeconds(60));
        consumed.consumedAt = Instant.now();

        assertStatus(410, () -> resource.validateChallenge(expired, session));
        assertStatus(410, () -> resource.validateChallenge(consumed, session));
    }

    @Test
    void rejectsChallengesBoundToAnotherSessionDeviceOrIdentity() {
        UUID identityId = UUID.randomUUID();
        UUID deviceId = UUID.randomUUID();
        AuthSession session = session("session-1", identityId, deviceId);
        IdentityOperationChallenge challenge = challenge(session, Instant.now().plusSeconds(60));

        AuthSession otherSession = session("session-2", identityId, deviceId);
        assertStatus(403, () -> resource.validateChallenge(challenge, otherSession));

        AuthSession otherDevice = session("session-1", identityId, UUID.randomUUID());
        assertStatus(403, () -> resource.validateChallenge(challenge, otherDevice));

        AuthSession otherIdentity = session("session-1", UUID.randomUUID(), deviceId);
        assertStatus(403, () -> resource.validateChallenge(challenge, otherIdentity));
    }

    private static AuthSession session(String id, UUID identityId, UUID deviceId) {
        AuthSession session = new AuthSession();
        session.id = id;
        session.identityId = identityId;
        session.deviceId = deviceId;
        return session;
    }

    private static IdentityOperationChallenge challenge(AuthSession session, Instant expiresAt) {
        IdentityOperationChallenge challenge = new IdentityOperationChallenge();
        challenge.sessionId = session.id;
        challenge.identityId = session.identityId;
        challenge.deviceId = session.deviceId;
        challenge.operation = "REGISTER_RECOVERY_KEY";
        challenge.expiresAt = expiresAt;
        return challenge;
    }

    private static void assertStatus(int expectedStatus, Executable operation) {
        WebApplicationException exception = assertThrows(WebApplicationException.class, operation::run);
        assertEquals(expectedStatus, exception.getResponse().getStatus());
    }

    @FunctionalInterface
    private interface Executable {
        void run() throws Exception;
    }
}
