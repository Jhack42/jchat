package org.benchmark.identity;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class RealtimeMessagePolicyTest {
    @Test
    void exposesValidatedRamPolicy() throws Exception {
        RealtimeMessagePolicy policy = policy("RAM", 60, 10, 1_024, 4_096, 5);

        policy.initialize();

        assertEquals("RAM", policy.response().mode());
        assertEquals(60, policy.response().messageTtlSeconds());
    }

    @Test
    void rejectsPostgresqlBecauseItIsNotImplemented() throws Exception {
        RealtimeMessagePolicy policy = policy("POSTGRESQL", 60, 10, 1_024, 4_096, 5);

        assertThrows(IllegalStateException.class, policy::initialize);
    }

    private static RealtimeMessagePolicy policy(
            String mode,
            long ttl,
            int maxMessages,
            int maxBytesRecipient,
            int maxBytesGlobal,
            long cleanupInterval) throws Exception {
        RealtimeMessagePolicy policy = new RealtimeMessagePolicy();
        set(policy, "configuredMode", mode);
        set(policy, "messageTtlSeconds", ttl);
        set(policy, "maxMessagesPerRecipient", maxMessages);
        set(policy, "maxBytesPerRecipient", maxBytesRecipient);
        set(policy, "maxBytesGlobal", maxBytesGlobal);
        set(policy, "cleanupIntervalSeconds", cleanupInterval);
        return policy;
    }

    private static void set(RealtimeMessagePolicy policy, String fieldName, Object value)
            throws Exception {
        Field field = RealtimeMessagePolicy.class.getDeclaredField(fieldName);
        field.setAccessible(true);
        field.set(policy, value);
    }
}
