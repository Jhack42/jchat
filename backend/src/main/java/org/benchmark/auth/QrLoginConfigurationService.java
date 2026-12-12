package org.benchmark.auth;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import org.eclipse.microprofile.config.inject.ConfigProperty;

@ApplicationScoped
public class QrLoginConfigurationService {
    private static final int SETTINGS_ID = 1;

    @Inject
    EntityManager entityManager;

    @ConfigProperty(name = "auth.qr-login-enabled", defaultValue = "false")
    boolean environmentEnabled;

    public record SettingsView(boolean enabled, String source, String updatedAt) {
    }

    @Transactional
    public SettingsView getSettings() {
        QrLoginSettings settings = entityManager.find(QrLoginSettings.class, SETTINGS_ID);
        if (settings == null) {
            return new SettingsView(environmentEnabled, "environment", null);
        }
        return toView(settings);
    }

    @Transactional
    public boolean isEnabled() {
        QrLoginSettings settings = entityManager.find(QrLoginSettings.class, SETTINGS_ID);
        return settings == null ? environmentEnabled : settings.enabled;
    }

    @Transactional
    public SettingsView update(boolean enabled, long administratorId) {
        QrLoginSettings settings = entityManager.find(QrLoginSettings.class, SETTINGS_ID);
        if (settings == null) {
            settings = new QrLoginSettings();
            settings.id = SETTINGS_ID;
            settings.enabled = enabled;
            settings.updatedBy = administratorId;
            entityManager.persist(settings);
        } else {
            settings.enabled = enabled;
            settings.updatedBy = administratorId;
            entityManager.merge(settings);
        }
        entityManager.flush();
        return toView(settings);
    }

    private SettingsView toView(QrLoginSettings settings) {
        return new SettingsView(
                settings.enabled,
                "database",
                settings.updatedAt == null ? null : settings.updatedAt.toString());
    }
}
