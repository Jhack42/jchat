package org.benchmark.identity;

import jakarta.enterprise.context.ApplicationScoped;

import java.time.Instant;
import java.util.concurrent.ConcurrentHashMap;

@ApplicationScoped
public class SessionRevocationConfirmationService {
    private final ConcurrentHashMap<String, Instant> confirmations = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Instant> requested = new ConcurrentHashMap<>();

    public void request(String sessionId) {
        if (sessionId != null && !sessionId.isBlank()) {
            requested.put(sessionId, Instant.now());
        }
    }

    public void markConfirmed(String sessionId) {
        if (sessionId != null && !sessionId.isBlank()) {
            confirmations.put(sessionId, Instant.now());
        }
    }

    public boolean isConfirmed(String sessionId) {
        return sessionId != null && confirmations.get(sessionId) != null;
    }

    public boolean isRequested(String sessionId) {
        return sessionId != null && requested.get(sessionId) != null;
    }
}
