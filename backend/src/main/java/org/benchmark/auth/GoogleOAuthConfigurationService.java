package org.benchmark.auth;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.util.Optional;

@ApplicationScoped
public class GoogleOAuthConfigurationService {
    private static final int SETTINGS_ID = 1;

    @Inject
    EntityManager entityManager;

    @Inject
    SmtpSecretCipher secretCipher;

    @ConfigProperty(name = "auth.google.client-id")
    Optional<String> environmentClientId = Optional.empty();

    @ConfigProperty(name = "auth.google.client-secret")
    Optional<String> environmentClientSecret = Optional.empty();

    public record Update(String clientId, String clientSecret, boolean enabled) {
    }

    public record SettingsView(
            String clientId,
            boolean enabled,
            boolean clientSecretConfigured,
            String source,
            String updatedAt) {
    }

    public record RuntimeSettings(String clientId, String clientSecret, boolean enabled) {
    }

    @Transactional
    public SettingsView getSettings() {
        GoogleOAuthSettings settings = entityManager.find(GoogleOAuthSettings.class, SETTINGS_ID);
        if (settings == null) {
            return environmentSettings();
        }
        return toView(settings);
    }

    @Transactional
    public SettingsView update(Update update, long administratorId) {
        validate(update);
        GoogleOAuthSettings settings = entityManager.find(GoogleOAuthSettings.class, SETTINGS_ID);
        boolean isNew = settings == null;
        if (isNew) {
            settings = new GoogleOAuthSettings();
            settings.id = SETTINGS_ID;
            settings.clientSecretCiphertext = null;
        }

        String clientId = update.clientId().trim();
        boolean hasNewSecret = update.clientSecret() != null && !update.clientSecret().isBlank();
        if (hasNewSecret) {
            settings.clientSecretCiphertext = secretCipher.encrypt(update.clientSecret());
        }
        if (update.enabled()
                && (clientId.isBlank() || settings.clientSecretCiphertext == null
                        || settings.clientSecretCiphertext.isBlank())) {
            throw new IllegalArgumentException(
                    "Ingresa el Client ID y el Client Secret para habilitar Google OAuth.");
        }

        settings.clientId = clientId;
        settings.enabled = update.enabled();
        settings.updatedBy = administratorId;
        if (isNew) {
            entityManager.persist(settings);
        } else {
            entityManager.merge(settings);
        }
        entityManager.flush();
        return toView(settings);
    }

    @Transactional
    public RuntimeSettings getRuntimeSettings() {
        GoogleOAuthSettings settings = entityManager.find(GoogleOAuthSettings.class, SETTINGS_ID);
        if (settings == null) {
            String clientId = configuredValue(environmentClientId.orElse(""));
            String clientSecret = configuredValue(environmentClientSecret.orElse(""));
            return new RuntimeSettings(clientId, clientSecret,
                    !clientId.isBlank() && !clientSecret.isBlank());
        }
        if (!settings.enabled) {
            return new RuntimeSettings(settings.clientId, "", false);
        }
        String clientSecret = settings.clientSecretCiphertext == null
                ? ""
                : secretCipher.decrypt(settings.clientSecretCiphertext);
        if (configuredValue(settings.clientId).isBlank() || clientSecret.isBlank()) {
            return new RuntimeSettings(settings.clientId, "", false);
        }
        return new RuntimeSettings(settings.clientId, clientSecret, true);
    }

    private SettingsView environmentSettings() {
        String clientId = configuredValue(environmentClientId.orElse(""));
        String clientSecret = configuredValue(environmentClientSecret.orElse(""));
        boolean hasCredentials = !clientId.isBlank() && !clientSecret.isBlank();
        String source = hasCredentials || !clientId.isBlank() || !clientSecret.isBlank()
                ? "environment"
                : "unconfigured";
        return new SettingsView(clientId, hasCredentials, !clientSecret.isBlank(), source, null);
    }

    private SettingsView toView(GoogleOAuthSettings settings) {
        return new SettingsView(settings.clientId, settings.enabled,
                settings.clientSecretCiphertext != null && !settings.clientSecretCiphertext.isBlank(),
                "database", settings.updatedAt == null ? null : settings.updatedAt.toString());
    }

    private void validate(Update update) {
        if (update == null) {
            throw new IllegalArgumentException("Datos de configuración requeridos.");
        }
        if (update.clientId() == null || update.clientId().length() > 512) {
            throw new IllegalArgumentException("El Client ID de Google no es válido.");
        }
        if (update.clientSecret() != null && update.clientSecret().length() > 4096) {
            throw new IllegalArgumentException("El Client Secret de Google es demasiado largo.");
        }
    }

    private String configuredValue(String value) {
        if (value == null || value.isBlank() || "not-configured".equalsIgnoreCase(value.trim())) {
            return "";
        }
        return value.trim();
    }
}
