package org.benchmark.backup;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import org.benchmark.auth.GoogleOAuthConfigurationService;
import org.benchmark.auth.GoogleOAuthSettings;
import org.benchmark.auth.QrLoginConfigurationService;
import org.benchmark.auth.SmtpSecretCipher;
import org.benchmark.auth.SmtpSettings;
import org.benchmark.auth.UserAccount;
import org.benchmark.identity.FederationServerProfileImageStore;
import org.benchmark.identity.FederationServerSigningService;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@ApplicationScoped
public class ConfigurationBackupService {
    private static final int PAYLOAD_VERSION = 1;
    private static final int MAX_USERS = 50_000;
    private static final int MAX_FEDERATION_ROWS = 100_000;
    private static final List<String> FEDERATION_TABLES = List.of(
            "servidor_instancia",
            "servidor_instancia_endpoints",
            "perfil_servidor",
            "federacion_servidores",
            "federacion_servidor_endpoints",
            "federacion_enlaces",
            "servidor_claves_firma",
            "federacion_claves_servidor",
            "federacion_alianzas_v1",
            "federacion_eventos_alianza_v1");

    @Inject
    EntityManager entityManager;

    @Inject
    ObjectMapper objectMapper;

    @Inject
    ConfigurationBackupCrypto crypto;

    @Inject
    ConfigurationBackupRestorer restorer;

    @Inject
    SmtpSecretCipher secretCipher;

    @Inject
    GoogleOAuthConfigurationService googleConfiguration;

    @Inject
    QrLoginConfigurationService qrConfiguration;

    @Inject
    FederationServerProfileImageStore imageStore;

    @Inject
    FederationServerSigningService signingService;

    public record ProviderBackup(
            String providerName,
            String externalId,
            LocalDateTime linkedAt,
            LocalDateTime lastUsed,
            boolean active) {
    }

    public record UserBackup(
            Long id,
            String username,
            String email,
            String passwordHash,
            String firstName,
            String lastName,
            String picture,
            boolean emailVerified,
            boolean enabled,
            boolean blocked,
            int failedAttempts,
            LocalDateTime blockedAt,
            LocalDateTime createdAt,
            LocalDateTime updatedAt,
            LocalDateTime lastAccessAt,
            String createdBy,
            String updatedBy,
            LocalDate birthDate,
            List<String> roles,
            List<ProviderBackup> providers) {
    }

    public record SmtpBackup(
            String senderAddress,
            String host,
            int port,
            String username,
            String password,
            String startTls,
            int timeoutSeconds,
            boolean mock,
            String loginMode,
            boolean tls,
            String authMethods,
            boolean verificationEnabled,
            boolean smtpTested,
            LocalDateTime smtpTestedAt,
            LocalDateTime updatedAt) {
    }

    public record GoogleBackup(
            boolean enabled,
            String clientId,
            String clientSecret,
            LocalDateTime updatedAt) {
    }

    public record BackupPayload(
            int version,
            LocalDateTime createdAt,
            List<UserBackup> users,
            SmtpBackup smtp,
            GoogleBackup google,
            boolean qrEnabled,
            Map<String, List<Map<String, Object>>> federationTables,
            String serverProfileImage,
            String signingPrivateKey) {
    }

    public record ImportSummary(
            String message,
            int importedUsers,
            boolean administratorLinked,
            boolean signingKeyRestored,
            int renamedUsernames) {
    }

    @Transactional
    public ConfigurationBackupCrypto.EncryptedArchive exportBackup(String password, boolean includeSigningKey) {
        BackupPayload payload = capturePayload(includeSigningKey);
        byte[] plaintext;
        try {
            plaintext = objectMapper.writeValueAsBytes(payload);
        } catch (Exception exception) {
            throw new ConfigurationBackupCrypto.BackupException(500, "No se pudo preparar el respaldo.", exception);
        }
        try {
            return crypto.encrypt(plaintext, password);
        } finally {
            java.util.Arrays.fill(plaintext, (byte) 0);
        }
    }

    public ImportSummary importBackup(
            ConfigurationBackupCrypto.EncryptedArchive archive,
            String password,
            long administratorId) {
        byte[] plaintext = crypto.decrypt(archive, password);
        BackupPayload payload;
        try {
            payload = objectMapper.readValue(plaintext, BackupPayload.class);
        } catch (Exception exception) {
            throw new ConfigurationBackupCrypto.BackupException(
                    400, "El contenido descifrado no es un respaldo de configuración válido.", exception);
        } finally {
            java.util.Arrays.fill(plaintext, (byte) 0);
        }
        validatePayload(payload);

        Path stagedKey = null;
        boolean federationDisabled = false;
        boolean enableFederationAfterKeyInstall = false;
        try {
            LocalServerKey localKey = localServerKey(payload);
            boolean keyIncluded = payload.signingPrivateKey() != null && !payload.signingPrivateKey().isBlank();
            if (keyIncluded) {
                stagedKey = signingService.stagePrivateKey(
                        payload.signingPrivateKey(), localKey.serverId(), localKey.publicKey());
                Map<String, Object> localServer =
                        payload.federationTables().get("servidor_instancia").get(0);
                enableFederationAfterKeyInstall =
                        Boolean.TRUE.equals(localServer.get("federacion_habilitada"));
                localServer.put("federacion_habilitada", false);
            } else if (localKey.publicKey() == null
                    || !signingService.configuredPrivateKeyMatches(localKey.serverId(), localKey.publicKey())) {
                disableFederationInPayload(payload);
                federationDisabled = true;
            }

            ConfigurationBackupRestorer.RestoreSummary restored =
                    restorer.restore(payload, administratorId);
            if (stagedKey != null) {
                try {
                    signingService.activateStagedPrivateKey(stagedKey);
                    stagedKey = null;
                    if (enableFederationAfterKeyInstall) {
                        restorer.enableLocalFederation();
                    }
                } catch (RuntimeException exception) {
                    restorer.disableLocalFederation();
                    throw new ConfigurationBackupCrypto.BackupException(
                            500,
                            "La configuración se importó, pero no se pudo instalar la clave privada; "
                                    + "la federación se dejó deshabilitada.",
                            exception);
                }
            }
            return new ImportSummary(
                    federationDisabled
                            ? "Configuración importada. La federación quedó deshabilitada porque no se restauró una clave privada compatible."
                            : "Configuración importada correctamente.",
                    restored.importedUsers(),
                    restored.administratorLinked(),
                    keyIncluded,
                    restored.renamedUsernames());
        } finally {
            if (stagedKey != null) {
                signingService.discardStagedPrivateKey(stagedKey);
            }
        }
    }

    private BackupPayload capturePayload(boolean includeSigningKey) {
        Map<String, List<Map<String, Object>>> federationTables = new java.util.LinkedHashMap<>();
        for (String table : FEDERATION_TABLES) {
            federationTables.put(table, readTable(table));
        }
        String profileImage = imageStore.read()
                .map(bytes -> Base64.getEncoder().encodeToString(bytes))
                .orElse(null);

        String signingPrivateKey = null;
        if (includeSigningKey) {
            List<?> rows = entityManager.createNativeQuery(
                            "SELECT servidor_id, clave_publica_firma "
                                    + "FROM public.servidor_instancia WHERE instancia_unica = TRUE")
                    .getResultList();
            Object[] localServer = rows.isEmpty() ? null : (Object[]) rows.get(0);
            if (localServer == null || localServer[1] == null) {
                throw new ConfigurationBackupCrypto.BackupException(
                        409, "Este servidor no tiene una clave pública de federación que se pueda respaldar.");
            }
            signingPrivateKey = signingService.privateKeyForBackup(
                    localServer[0].toString(), (byte[]) localServer[1]);
        }

        return new BackupPayload(
                PAYLOAD_VERSION,
                LocalDateTime.now(),
                captureUsers(),
                captureSmtp(),
                captureGoogle(),
                qrConfiguration.getSettings().enabled(),
                federationTables,
                profileImage,
                signingPrivateKey);
    }

    private List<UserBackup> captureUsers() {
        List<UserAccount> accounts = entityManager.createQuery(
                        "FROM UserAccount u ORDER BY u.id", UserAccount.class)
                .getResultList();
        if (accounts.size() > MAX_USERS) {
            throw new ConfigurationBackupCrypto.BackupException(413, "Hay demasiadas cuentas para un respaldo.");
        }
        List<UserBackup> users = new ArrayList<>(accounts.size());
        for (UserAccount account : accounts) {
            List<?> roleRows = entityManager.createNativeQuery(
                            "SELECT r.nombre FROM public.roles r "
                                    + "JOIN public.user_roles ur ON ur.role_id = r.id "
                                    + "WHERE ur.user_id = :userId ORDER BY r.priority DESC")
                    .setParameter("userId", account.id)
                    .getResultList();
            List<String> roles = roleRows.stream()
                    .map(String.class::cast)
                    .toList();
            List<?> providerRows = entityManager.createNativeQuery("""
                    SELECT p.nombre, up.id_proveedor_externo,
                           up.fecha_vinculacion, up.ultimo_uso, up.activo
                    FROM public.user_proveedores up
                    JOIN public.proveedores p ON p.id = up.proveedor_id
                    WHERE up.user_id = :userId
                    ORDER BY p.nombre
                    """)
                    .setParameter("userId", account.id)
                    .getResultList();
            List<ProviderBackup> providers = new ArrayList<>(providerRows.size());
            for (Object providerRow : providerRows) {
                Object[] row = (Object[]) providerRow;
                providers.add(new ProviderBackup(
                        (String) row[0],
                        (String) row[1],
                        localDateTime(row[2]),
                        localDateTime(row[3]),
                        Boolean.TRUE.equals(row[4])));
            }
            users.add(new UserBackup(
                    account.id,
                    account.username,
                    account.email,
                    account.passwordHash,
                    account.firstName,
                    account.lastName,
                    account.picture,
                    account.emailVerified,
                    account.enabled,
                    account.blocked,
                    account.failedAttempts,
                    account.blockedAt,
                    account.createdAt,
                    account.updatedAt,
                    account.lastAccessAt,
                    account.createdBy,
                    account.updatedBy,
                    account.birthDate,
                    roles,
                    providers));
        }
        return users;
    }

    private SmtpBackup captureSmtp() {
        SmtpSettings settings = entityManager.find(SmtpSettings.class, 1);
        if (settings == null) return null;
        String password = settings.passwordCiphertext == null
                ? null
                : secretCipher.decrypt(settings.passwordCiphertext);
        return new SmtpBackup(
                settings.senderAddress,
                settings.host,
                settings.port,
                settings.username,
                password,
                settings.startTls,
                settings.timeoutSeconds,
                settings.mock,
                settings.loginMode,
                settings.tls,
                settings.authMethods,
                settings.verificationEnabled,
                settings.smtpTested,
                settings.smtpTestedAt,
                settings.updatedAt);
    }

    private GoogleBackup captureGoogle() {
        GoogleOAuthSettings settings = entityManager.find(GoogleOAuthSettings.class, 1);
        if (settings == null) {
            GoogleOAuthConfigurationService.RuntimeSettings runtime = googleConfiguration.getRuntimeSettings();
            if (runtime.clientId().isBlank() && runtime.clientSecret().isBlank() && !runtime.enabled()) {
                return null;
            }
            return new GoogleBackup(
                    runtime.enabled(), runtime.clientId(), runtime.clientSecret(), LocalDateTime.now());
        }
        String secret = settings.clientSecretCiphertext == null
                ? null
                : secretCipher.decrypt(settings.clientSecretCiphertext);
        return new GoogleBackup(settings.enabled, settings.clientId, secret, settings.updatedAt);
    }

    private List<Map<String, Object>> readTable(String table) {
        String json = (String) entityManager.createNativeQuery(
                        "SELECT COALESCE(jsonb_agg(to_jsonb(snapshot_row)), '[]'::jsonb)::text "
                                + "FROM (SELECT * FROM public." + table + ") snapshot_row")
                .getSingleResult();
        try {
            return objectMapper.readValue(json, new TypeReference<>() {
            });
        } catch (Exception exception) {
            throw new ConfigurationBackupCrypto.BackupException(
                    500, "No se pudo exportar la configuración federada.", exception);
        }
    }

    private void validatePayload(BackupPayload payload) {
        if (payload == null
                || payload.version() != PAYLOAD_VERSION
                || payload.users() == null
                || payload.users().isEmpty()
                || payload.users().size() > MAX_USERS
                || payload.federationTables() == null
                || !payload.federationTables().keySet().equals(Set.copyOf(FEDERATION_TABLES))) {
            throw new ConfigurationBackupCrypto.BackupException(
                    400, "El respaldo está incompleto o usa una versión no compatible.");
        }
        int tableRows = 0;
        for (String table : FEDERATION_TABLES) {
            List<Map<String, Object>> rows = payload.federationTables().get(table);
            if (rows == null) {
                throw new ConfigurationBackupCrypto.BackupException(
                        400, "El respaldo no contiene todas las tablas de federación requeridas.");
            }
            tableRows += rows.size();
            if (tableRows > MAX_FEDERATION_ROWS) {
                throw new ConfigurationBackupCrypto.BackupException(
                        413, "El respaldo contiene demasiados registros de federación.");
            }
        }
        List<Map<String, Object>> localServers = payload.federationTables().get("servidor_instancia");
        if (localServers.size() != 1) {
            throw new ConfigurationBackupCrypto.BackupException(
                    400, "El respaldo debe contener la identidad de un solo servidor local.");
        }
        Set<String> normalizedEmails = new HashSet<>();
        Set<Long> userIds = new HashSet<>();
        for (UserBackup user : payload.users()) {
            if (user == null
                    || user.id() == null
                    || user.email() == null
                    || user.email().isBlank()
                    || user.email().length() > 255
                    || user.username() == null
                    || user.username().isBlank()
                    || user.username().length() > 100
                    || exceeds(user.passwordHash(), 255)
                    || exceeds(user.firstName(), 100)
                    || exceeds(user.lastName(), 100)
                    || exceeds(user.picture(), 500)
                    || !normalizedEmails.add(user.email().trim().toLowerCase(java.util.Locale.ROOT))
                    || !userIds.add(user.id())) {
                throw new ConfigurationBackupCrypto.BackupException(
                        400, "El respaldo contiene usuarios duplicados o incompletos.");
            }
            if (user.roles() != null
                    && user.roles().stream().anyMatch(role ->
                            !"ROLE_ADMIN".equals(role) && !"ROLE_USER".equals(role))) {
                throw new ConfigurationBackupCrypto.BackupException(
                        400, "El respaldo contiene un rol de usuario no compatible.");
            }
            if (user.providers() != null
                    && (user.providers().size() > 2
                    || user.providers().stream().anyMatch(provider ->
                            provider == null
                                    || (!"LOCAL".equals(provider.providerName())
                                    && !"GOOGLE".equals(provider.providerName()))
                                    || exceeds(provider.externalId(), 255)))) {
                throw new ConfigurationBackupCrypto.BackupException(
                        400, "El respaldo contiene proveedores de inicio de sesión no compatibles.");
            }
        }
        if (payload.smtp() != null) {
            SmtpBackup smtp = payload.smtp();
            if (smtp.senderAddress() == null || smtp.senderAddress().isBlank()
                    || smtp.senderAddress().length() > 320
                    || smtp.host() == null || smtp.host().isBlank() || smtp.host().length() > 255
                    || smtp.port() < 1 || smtp.port() > 65535
                    || smtp.username() == null || exceeds(smtp.username(), 320)
                    || exceeds(smtp.password(), 4096)
                    || smtp.startTls() == null
                    || !Set.of("DISABLED", "OPTIONAL", "REQUIRED").contains(smtp.startTls())
                    || smtp.timeoutSeconds() < 1 || smtp.timeoutSeconds() > 120
                    || smtp.loginMode() == null
                    || !Set.of("DISABLED", "NONE", "REQUIRED", "XOAUTH2").contains(smtp.loginMode())
                    || smtp.authMethods() == null || exceeds(smtp.authMethods(), 256)) {
                throw new ConfigurationBackupCrypto.BackupException(
                        400, "La configuración SMTP del respaldo no es válida.");
            }
        }
        if (payload.google() != null
                && (payload.google().clientId() == null
                || payload.google().clientId().length() > 512
                || exceeds(payload.google().clientSecret(), 4096))) {
            throw new ConfigurationBackupCrypto.BackupException(
                    400, "La configuración de Google del respaldo no es válida.");
        }
        if (payload.serverProfileImage() != null && payload.serverProfileImage().length() > 16 * 1024 * 1024) {
            throw new ConfigurationBackupCrypto.BackupException(413, "La imagen del servidor del respaldo es demasiado grande.");
        }
        if (payload.signingPrivateKey() != null && payload.signingPrivateKey().length() > 16_384) {
            throw new ConfigurationBackupCrypto.BackupException(413, "La clave privada del respaldo es demasiado grande.");
        }
        for (List<Map<String, Object>> rows : payload.federationTables().values()) {
            if (rows.stream().anyMatch(java.util.Objects::isNull)) {
                throw new ConfigurationBackupCrypto.BackupException(
                        400, "El respaldo contiene una fila de federación inválida.");
            }
        }
    }

    private LocalServerKey localServerKey(BackupPayload payload) {
        Map<String, Object> row = payload.federationTables().get("servidor_instancia").get(0);
        Object serverId = row.get("servidor_id");
        Object keyValue = row.get("clave_publica_firma");
        if (serverId == null || keyValue == null) {
            if (payload.signingPrivateKey() != null && !payload.signingPrivateKey().isBlank()) {
                throw new ConfigurationBackupCrypto.BackupException(
                        400, "El respaldo incluye una clave privada sin una clave pública de servidor.");
            }
            return new LocalServerKey(serverId == null ? "" : serverId.toString(), null);
        }
        byte[] publicKey = postgresBytea(keyValue);
        try {
            java.util.UUID.fromString(serverId.toString());
        } catch (IllegalArgumentException exception) {
            throw new ConfigurationBackupCrypto.BackupException(
                    400, "La identidad del servidor del respaldo no es válida.", exception);
        }
        if (publicKey.length != 32) {
            throw new ConfigurationBackupCrypto.BackupException(
                    400, "La clave pública de federación del respaldo no es válida.");
        }
        return new LocalServerKey(serverId.toString(), publicKey);
    }

    private void disableFederationInPayload(BackupPayload payload) {
        Map<String, Object> row = payload.federationTables().get("servidor_instancia").get(0);
        row.put("federacion_habilitada", false);
    }

    private static byte[] postgresBytea(Object value) {
        if (value instanceof byte[] bytes) return bytes;
        String encoded = value.toString();
        if (!encoded.startsWith("\\x") || encoded.length() < 4 || encoded.length() % 2 != 0) {
            throw new ConfigurationBackupCrypto.BackupException(
                    400, "La clave pública de federación del respaldo no es válida.");
        }
        try {
            return java.util.HexFormat.of().parseHex(encoded.substring(2));
        } catch (IllegalArgumentException exception) {
            throw new ConfigurationBackupCrypto.BackupException(
                    400, "La clave pública de federación del respaldo no es válida.", exception);
        }
    }

    private static LocalDateTime localDateTime(Object value) {
        if (value == null) return null;
        if (value instanceof LocalDateTime dateTime) return dateTime;
        if (value instanceof java.sql.Timestamp timestamp) return timestamp.toLocalDateTime();
        return LocalDateTime.parse(value.toString());
    }

    private static boolean exceeds(String value, int maximumLength) {
        return value != null && value.length() > maximumLength;
    }

    private record LocalServerKey(String serverId, byte[] publicKey) {
    }
}
