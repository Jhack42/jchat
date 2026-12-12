package org.benchmark.auth;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import io.vertx.ext.mail.LoginOption;
import io.vertx.ext.mail.StartTLSOptions;

import java.util.Arrays;
import java.util.Locale;
import java.util.Set;

@ApplicationScoped
public class SmtpConfigurationService {
    private static final int SETTINGS_ID = 1;
    private static final Set<String> SUPPORTED_AUTH_METHODS =
            Set.of("PLAIN", "LOGIN", "XOAUTH2", "CRAM-MD5", "DIGEST-MD5", "SCRAM-SHA-1", "SCRAM-SHA-256");

    @Inject
    EntityManager entityManager;

    @Inject
    SmtpSecretCipher secretCipher;

    public record Update(
            String from,
            String host,
            int port,
            String username,
            String password,
            String startTls,
            int timeoutSeconds,
            boolean mock,
            String login,
            boolean tls,
            String authMethods,
            boolean verificationEnabled) {
    }

    public record SettingsView(
            String from,
            String host,
            int port,
            String username,
            String startTls,
            int timeoutSeconds,
            boolean mock,
            String login,
            boolean tls,
            String authMethods,
            boolean verificationEnabled,
            boolean smtpTested,
            boolean passwordConfigured,
            String updatedAt) {
    }

    public record RuntimeSettings(
            String from,
            String host,
            int port,
            String username,
            String password,
            String startTls,
            int timeoutSeconds,
            boolean mock,
            String login,
            boolean tls,
            String authMethods) {
    }

    @Transactional
    public SettingsView getSettings() {
        return toView(entityManager.find(SmtpSettings.class, SETTINGS_ID));
    }

    @Transactional
    public SettingsView update(Update update, long administratorId) {
        validate(update);
        SmtpSettings settings = entityManager.find(SmtpSettings.class, SETTINGS_ID);
        boolean isNew = settings == null;
        if (isNew) {
            settings = new SmtpSettings();
            settings.id = SETTINGS_ID;
        }
        boolean connectionChanged = isNew || connectionChanged(settings, update);
        if (update.verificationEnabled() && (connectionChanged || !settings.smtpTested)) {
            throw new IllegalArgumentException(
                    "Guarda la configuración y envía un correo de prueba antes de habilitar la verificación.");
        }
        String password = normalizeSmtpPassword(update.password());
        boolean authenticationRequired = authenticationRequired(update.login());
        if (!update.mock() && authenticationRequired
                && isBlank(password) && settings.passwordCiphertext == null) {
            throw new IllegalArgumentException("Ingresa la contraseña SMTP.");
        }
        if (!isBlank(password)) {
            if (password.length() > 4096) {
                throw new IllegalArgumentException("La contraseña SMTP es demasiado larga.");
            }
            settings.passwordCiphertext = secretCipher.encrypt(password);
        }
        settings.senderAddress = update.from().trim();
        settings.host = update.host().trim();
        settings.port = update.port();
        settings.username = update.username().trim();
        settings.startTls = update.startTls();
        settings.timeoutSeconds = update.timeoutSeconds();
        settings.mock = update.mock();
        settings.loginMode = update.login();
        settings.tls = update.tls();
        settings.authMethods = normalizeAuthMethods(update.authMethods());
        settings.verificationEnabled = update.verificationEnabled();
        if (connectionChanged) {
            settings.smtpTested = false;
            settings.smtpTestedAt = null;
        }
        settings.updatedBy = administratorId;
        if (isNew) {
            entityManager.persist(settings);
        } else {
            entityManager.merge(settings);
        }
        entityManager.flush();
        return toView(settings);
    }

    static String normalizeSmtpPassword(String password) {
        if (password == null) return "";
        return password.codePoints()
                .filter(Character::isLetter)
                .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append)
                .toString();
    }

    @Transactional
    public void markTested(long administratorId) {
        SmtpSettings settings = entityManager.find(SmtpSettings.class, SETTINGS_ID);
        if (settings == null) {
            throw new EmailService.MailConfigurationException(
                    "Configura el servicio SMTP desde el panel de administración.");
        }
        settings.smtpTested = true;
        settings.smtpTestedAt = java.time.LocalDateTime.now();
        settings.updatedBy = administratorId;
        entityManager.merge(settings);
    }

    @Transactional
    public RuntimeSettings getRuntimeSettings() {
        SmtpSettings settings = entityManager.find(SmtpSettings.class, SETTINGS_ID);
        if (settings == null) {
            throw new EmailService.MailConfigurationException(
                    "Configura el servicio SMTP desde el panel de administración.");
        }
        String password;
        try {
            password = settings.passwordCiphertext == null
                    ? ""
                    : secretCipher.decrypt(settings.passwordCiphertext);
        } catch (IllegalStateException e) {
            throw new EmailService.MailConfigurationException(
                    "No se pudo descifrar la contraseña SMTP. Verifica SMTP_CONFIG_ENCRYPTION_KEY.", e);
        }
        if (!settings.mock && authenticationRequired(settings.loginMode) && password.isBlank()) {
            throw new EmailService.MailConfigurationException("La contraseña SMTP no está configurada.");
        }
        return new RuntimeSettings(settings.senderAddress, settings.host, settings.port,
                settings.username, password, settings.startTls, settings.timeoutSeconds,
                settings.mock, settings.loginMode, settings.tls, settings.authMethods);
    }

    @Transactional
    public boolean isEmailVerificationEnabled() {
        SmtpSettings settings = entityManager.find(SmtpSettings.class, SETTINGS_ID);
        return settings != null && settings.verificationEnabled;
    }

    private SettingsView toView(SmtpSettings settings) {
        if (settings == null) {
            return new SettingsView("", "", 587, "", "REQUIRED", 5, false, "REQUIRED",
                    false, "PLAIN LOGIN", false, false, false, null);
        }
        return new SettingsView(settings.senderAddress, settings.host, settings.port,
                settings.username, settings.startTls, settings.timeoutSeconds, settings.mock,
                settings.loginMode, settings.tls, settings.authMethods,
                settings.verificationEnabled, settings.smtpTested,
                settings.passwordCiphertext != null,
                settings.updatedAt == null ? null : settings.updatedAt.toString());
    }

    private boolean connectionChanged(SmtpSettings settings, Update update) {
        return !settings.senderAddress.equals(update.from().trim())
                || !settings.host.equals(update.host().trim())
                || settings.port != update.port()
                || !settings.username.equals(update.username().trim())
                || !settings.startTls.equals(update.startTls())
                || settings.timeoutSeconds != update.timeoutSeconds()
                || settings.mock != update.mock()
                || !settings.loginMode.equals(update.login())
                || settings.tls != update.tls()
                || !settings.authMethods.equals(normalizeAuthMethods(update.authMethods()))
                || !isBlank(normalizeSmtpPassword(update.password()));
    }

    private void validate(Update update) {
        if (update == null) {
            throw new IllegalArgumentException("Datos de configuración requeridos.");
        }
        if (isBlank(update.from()) || !validEmail(update.from())) {
            throw new IllegalArgumentException("Escribe un correo remitente válido.");
        }
        if (isBlank(update.host()) || update.host().length() > 255
                || update.host().chars().anyMatch(Character::isWhitespace)) {
            throw new IllegalArgumentException("Escribe un host SMTP válido.");
        }
        if (update.port() < 1 || update.port() > 65535) {
            throw new IllegalArgumentException("El puerto debe estar entre 1 y 65535.");
        }
        if (authenticationRequired(update.login())
                && (isBlank(update.username()) || !validEmail(update.username()))) {
            throw new IllegalArgumentException("Escribe un usuario SMTP válido.");
        }
        if (update.timeoutSeconds() < 1 || update.timeoutSeconds() > 120) {
            throw new IllegalArgumentException("El tiempo de espera debe estar entre 1 y 120 segundos.");
        }
        if (!validStartTls(update.startTls())) {
            throw new IllegalArgumentException("El modo STARTTLS no es válido.");
        }
        if (!validLogin(update.login())) {
            throw new IllegalArgumentException("El modo de autenticación no es válido.");
        }
        if (!validAuthMethods(update.authMethods())) {
            throw new IllegalArgumentException("Los métodos de autenticación SMTP no son válidos.");
        }
        if (update.verificationEnabled() && update.mock()) {
            throw new IllegalArgumentException(
                    "Desactiva el modo de prueba antes de habilitar la verificación por correo.");
        }
    }

    private boolean validStartTls(String value) {
        if (value == null) return false;
        try {
            StartTLSOptions.valueOf(value);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private boolean validLogin(String value) {
        if (value == null) return false;
        try {
            LoginOption.valueOf(value);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private boolean authenticationRequired(String login) {
        return !"DISABLED".equals(login) && !"NONE".equals(login);
    }

    private boolean validAuthMethods(String value) {
        if (isBlank(value) || value.length() > 256) return false;
        return Arrays.stream(value.trim().toUpperCase(Locale.ROOT).split("\\s+"))
                .allMatch(SUPPORTED_AUTH_METHODS::contains);
    }

    private String normalizeAuthMethods(String value) {
        return String.join(" ", value.trim().toUpperCase(Locale.ROOT).split("\\s+"));
    }

    private boolean validEmail(String value) {
        return value != null && value.length() <= 320
                && value.matches("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$");
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
