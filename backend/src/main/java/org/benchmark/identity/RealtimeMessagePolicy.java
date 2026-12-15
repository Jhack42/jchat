package org.benchmark.identity;

import jakarta.annotation.PostConstruct;
import jakarta.enterprise.context.ApplicationScoped;
import org.eclipse.microprofile.config.inject.ConfigProperty;

@ApplicationScoped
public class RealtimeMessagePolicy {
    public enum Mode {
        NONE,
        RAM
    }

    @ConfigProperty(name = "realtime.message-persistence-mode", defaultValue = "NONE")
    String configuredMode;

    @ConfigProperty(name = "realtime.ram-message-ttl-seconds", defaultValue = "86400")
    long messageTtlSeconds;

    @ConfigProperty(name = "realtime.ram-max-messages-per-recipient", defaultValue = "1000")
    int maxMessagesPerRecipient;

    @ConfigProperty(name = "realtime.ram-max-bytes-per-recipient", defaultValue = "16777216")
    int maxBytesPerRecipient;

    @ConfigProperty(name = "realtime.ram-max-bytes-global", defaultValue = "134217728")
    int maxBytesGlobal;

    @ConfigProperty(name = "realtime.ram-cleanup-interval-seconds", defaultValue = "60")
    long cleanupIntervalSeconds;

    private Mode mode;

    @PostConstruct
    void initialize() {
        try {
            mode = Mode.valueOf(configuredMode.trim().toUpperCase());
        } catch (IllegalArgumentException exception) {
            throw new IllegalStateException(
                    "REALTIME_MESSAGE_PERSISTENCE_MODE debe ser NONE o RAM.", exception);
        }
        if (mode == Mode.RAM && (
                messageTtlSeconds <= 0
                        || maxMessagesPerRecipient <= 0
                        || maxBytesPerRecipient <= 0
                        || maxBytesGlobal <= 0
                        || cleanupIntervalSeconds <= 0
                        || maxBytesPerRecipient > maxBytesGlobal)) {
            throw new IllegalStateException(
                    "La configuración RAM de mensajes Realtime contiene límites inválidos.");
        }
    }

    public Response response() {
        return new Response(
                mode.name(),
                messageTtlSeconds,
                maxMessagesPerRecipient,
                maxBytesPerRecipient,
                maxBytesGlobal,
                cleanupIntervalSeconds);
    }

    public record Response(
            String mode,
            long messageTtlSeconds,
            int maxMessagesPerRecipient,
            int maxBytesPerRecipient,
            int maxBytesGlobal,
            long cleanupIntervalSeconds) {
    }
}
