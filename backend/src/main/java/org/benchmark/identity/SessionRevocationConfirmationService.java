package org.benchmark.identity;

import jakarta.enterprise.context.ApplicationScoped;

import java.time.Instant;
import java.util.concurrent.ConcurrentHashMap;

@ApplicationScoped
public class SessionRevocationConfirmationService {
    private final ConcurrentHashMap<String, Instant> confirmations = new ConcurrentHashMap<>();

    public void markConfirmed(String sessionId) {
        if (sessionId != null && !sessionId.isBlank()) {
            confirmations.put(sessionId, Instant.now());
        }
    }

    public boolean isConfirmed(String sessionId) {
        return sessionId != null && confirmations.get(sessionId) != null;
    }
}
