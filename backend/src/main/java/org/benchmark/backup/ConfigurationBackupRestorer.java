package org.benchmark.backup;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import org.benchmark.auth.SmtpSecretCipher;
import org.benchmark.auth.UserAccount;
import org.benchmark.identity.FederationServerProfileImageStore;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@ApplicationScoped
public class ConfigurationBackupRestorer {
    private static final List<String> FEDERATION_IMPORT_ORDER = List.of(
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
    SmtpSecretCipher secretCipher;

    @Inject
    FederationServerProfileImageStore imageStore;

    @Inject
    ObjectMapper objectMapper;

    public record RestoreSummary(
            int importedUsers,
            boolean administratorLinked,
            int renamedUsernames) {
    }

    @Transactional
    public RestoreSummary restore(ConfigurationBackupService.BackupPayload payload, long administratorId) {
        requireAdministrator(administratorId);
        requireFreshTarget();
        RestoreUsersResult imported = restoreUsers(payload.users(), administratorId);
        ensureAdministratorRole(administratorId);
        restoreSmtp(payload.smtp(), administratorId);
        restoreGoogle(payload.google(), administratorId);
        restoreQr(payload.qrEnabled(), administratorId);
        restoreFederationTables(payload.federationTables());
        restoreProfileImage(payload.serverProfileImage());

        boolean administratorLinked = payload.users().stream()
                .anyMatch(user -> normalizedEmail(user.email()).equals(currentAdministratorEmail(administratorId)));
        return new RestoreSummary(imported.userIds().size(), administratorLinked, imported.renamedUsernames());
    }

    @Transactional
    public void disableLocalFederation() {
        entityManager.createNativeQuery(
                        "UPDATE public.servidor_instancia SET federacion_habilitada = FALSE "
                                + "WHERE instancia_unica = TRUE")
                .executeUpdate();
    }

    @Transactional
    public void enableLocalFederation() {
        int updated = entityManager.createNativeQuery("""
                UPDATE public.servidor_instancia
                SET federacion_habilitada = TRUE
                WHERE instancia_unica = TRUE
                  AND clave_publica_firma IS NOT NULL
                  AND identificador_clave_actual IS NOT NULL
                """)
                .executeUpdate();
        if (updated != 1) {
            throw new IllegalStateException(
                    "No se pudo habilitar la federación: falta la identidad o la clave pública del servidor.");
        }
    }

    private void requireAdministrator(long administratorId) {
        List<?> ids = entityManager.createNativeQuery(
                        "SELECT ur.user_id FROM public.user_roles ur "
                                + "JOIN public.roles r ON r.id = ur.role_id "
                                + "WHERE ur.user_id = :userId AND r.nombre = 'ROLE_ADMIN' "
                                + "AND COALESCE(r.is_active, TRUE) = TRUE")
                .setParameter("userId", administratorId)
                .setMaxResults(1)
                .getResultList();
        if (ids.isEmpty()) {
            throw new ConfigurationBackupCrypto.BackupException(403, "Solo un administrador puede importar respaldos.");
        }
    }

    private void requireFreshTarget() {
        long userCount = count("public.\"user\"");
        if (userCount != 1) {
            throw new ConfigurationBackupCrypto.BackupException(
                    409, "La importación requiere una instalación nueva con solo la cuenta del administrador.");
        }
        for (String table : List.of(
                "servidor_instancia_endpoints",
                "perfil_servidor",
                "federacion_servidores",
                "federacion_servidor_endpoints",
                "federacion_enlaces",
                "servidor_claves_firma",
                "federacion_claves_servidor",
                "federacion_alianzas_v1",
                "federacion_eventos_alianza_v1")) {
            if (count("public." + table) != 0) {
                throw new ConfigurationBackupCrypto.BackupException(
                        409, "La base de datos ya contiene datos de federación; no se reemplazó ninguna configuración.");
            }
        }
        if (count("public.servidor_instancia") != 1) {
            throw new ConfigurationBackupCrypto.BackupException(
                    409, "No se encontró la identidad local inicial necesaria para importar el respaldo.");
        }
    }

    private long count(String table) {
        return ((Number) entityManager.createNativeQuery("SELECT COUNT(*) FROM " + table).getSingleResult())
                .longValue();
    }

    private RestoreUsersResult restoreUsers(
            List<ConfigurationBackupService.UserBackup> users,
            long administratorId) {
        if (users == null || users.isEmpty()) {
            throw new ConfigurationBackupCrypto.BackupException(400, "El respaldo no contiene usuarios.");
        }
        UserAccount currentAdministrator = entityManager.find(UserAccount.class, administratorId);
        String currentEmail = normalizedEmail(currentAdministrator.email);
        Map<Long, Long> remappedIds = new HashMap<>();
        Set<String> importedEmails = new HashSet<>();
        Set<String> importedUsernames = new HashSet<>();
        int renamedUsernames = 0;

        for (ConfigurationBackupService.UserBackup backup : users) {
            String email = normalizedEmail(backup.email());
            if (backup.id() == null || !importedEmails.add(email)
                    || backup.username() == null || backup.username().isBlank()
                    || !importedUsernames.add(backup.username())) {
                throw new ConfigurationBackupCrypto.BackupException(
                        400, "El respaldo contiene cuentas duplicadas o datos de usuario incompletos.");
            }

            UserAccount account = findByEmail(email);
            boolean isLinkedAdministrator = currentEmail.equals(email);
            if (account != null && (!isLinkedAdministrator || !administratorIdEquals(account, administratorId))) {
                throw new ConfigurationBackupCrypto.BackupException(
                        409, "El correo del respaldo ya pertenece a otra cuenta de esta instalación.");
            }
            if (account == null) {
                UserAccount usernameOwner = findByUsername(backup.username());
                if (usernameOwner != null) {
                    backup = withUsername(backup, availableUsername(backup.username()));
                    renamedUsernames++;
                }
                account = new UserAccount();
            }

            boolean existingAccount = account.id != null;
            copyAccount(backup, account, isLinkedAdministrator);
            if (!existingAccount) {
                entityManager.persist(account);
            }
            entityManager.flush();
            if (account.id == null) {
                throw new IllegalStateException("No se pudo asignar un identificador al usuario importado.");
            }
            if (existingAccount) {
                entityManager.createNativeQuery("""
                        UPDATE public."user"
                        SET fecha_creacion = :createdAt, fecha_actualizacion = :updatedAt
                        WHERE id = :userId
                        """)
                        .setParameter("createdAt", backup.createdAt() == null
                                ? account.createdAt
                                : backup.createdAt())
                        .setParameter("updatedAt", backup.updatedAt())
                        .setParameter("userId", account.id)
                        .executeUpdate();
                entityManager.refresh(account);
            }

            replaceRoles(account.id, isLinkedAdministrator ? "ROLE_ADMIN" : restoredRole(backup.roles()));
            restoreProviders(account.id, backup.providers());
            remappedIds.put(backup.id(), account.id);
        }
        return new RestoreUsersResult(remappedIds, renamedUsernames);
    }

    private static ConfigurationBackupService.UserBackup withUsername(
            ConfigurationBackupService.UserBackup user,
            String username) {
        return new ConfigurationBackupService.UserBackup(
                user.id(), username, user.email(), user.passwordHash(), user.firstName(),
                user.lastName(), user.picture(), user.emailVerified(), user.enabled(),
                user.blocked(), user.failedAttempts(), user.blockedAt(), user.createdAt(),
                user.updatedAt(), user.lastAccessAt(), user.createdBy(), user.updatedBy(),
                user.birthDate(), user.roles(), user.providers());
    }

    private String availableUsername(String original) {
        String suffix = "_restored";
        int sequence = 1;
        while (true) {
            String numberedSuffix = sequence == 1 ? suffix : suffix + "_" + sequence;
            int prefixLength = Math.max(1, 100 - numberedSuffix.length());
            String candidate = original.substring(0, Math.min(original.length(), prefixLength)) + numberedSuffix;
            if (findByUsername(candidate) == null) return candidate;
            sequence++;
        }
    }

    private static boolean administratorIdEquals(UserAccount user, long administratorId) {
        return user.id != null && user.id == administratorId;
    }

    private void copyAccount(
            ConfigurationBackupService.UserBackup backup,
            UserAccount account,
            boolean linkedAdministrator) {
        account.username = backup.username();
        account.email = normalizedEmail(backup.email());
        account.passwordHash = backup.passwordHash();
        account.firstName = backup.firstName();
        account.lastName = backup.lastName();
        account.picture = backup.picture();
        account.emailVerified = linkedAdministrator || backup.emailVerified();
        account.enabled = linkedAdministrator || backup.enabled();
        account.blocked = linkedAdministrator ? false : backup.blocked();
        account.failedAttempts = linkedAdministrator ? 0 : backup.failedAttempts();
        account.blockedAt = linkedAdministrator ? null : backup.blockedAt();
        account.verificationToken = null;
        account.verificationExpiresAt = null;
        if (account.createdAt == null) {
            account.createdAt = backup.createdAt() == null ? LocalDateTime.now() : backup.createdAt();
        }
        account.updatedAt = backup.updatedAt();
        account.lastAccessAt = backup.lastAccessAt();
        account.createdBy = backup.createdBy();
        account.updatedBy = backup.updatedBy();
        account.birthDate = backup.birthDate();
    }

    private UserAccount findByEmail(String email) {
        return entityManager.createQuery(
                        "FROM UserAccount u WHERE LOWER(u.email) = :email", UserAccount.class)
                .setParameter("email", email)
                .getResultStream()
                .findFirst()
                .orElse(null);
    }

    private UserAccount findByUsername(String username) {
        return entityManager.createQuery(
                        "FROM UserAccount u WHERE u.username = :username", UserAccount.class)
                .setParameter("username", username)
                .getResultStream()
                .findFirst()
                .orElse(null);
    }

    private String currentAdministratorEmail(long administratorId) {
        UserAccount administrator = entityManager.find(UserAccount.class, administratorId);
        return normalizedEmail(administrator.email);
    }

    private static String normalizedEmail(String email) {
        return email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
    }

    private record RestoreUsersResult(Map<Long, Long> userIds, int renamedUsernames) {
    }

    private static String restoredRole(List<String> roles) {
        if (roles != null && roles.contains("ROLE_ADMIN")) return "ROLE_ADMIN";
        return "ROLE_USER";
    }

    private void ensureAdministratorRole(long administratorId) {
        replaceRoles(administratorId, "ROLE_ADMIN");
    }

    private void replaceRoles(long userId, String roleName) {
        Object roleId = roleId(roleName);
        entityManager.createNativeQuery("DELETE FROM public.user_roles WHERE user_id = :userId")
                .setParameter("userId", userId)
                .executeUpdate();
        entityManager.createNativeQuery(
                        "INSERT INTO public.user_roles (user_id, role_id) VALUES (:userId, :roleId)")
                .setParameter("userId", userId)
                .setParameter("roleId", roleId)
                .executeUpdate();
    }

    private Object roleId(String roleName) {
        List<?> ids = entityManager.createNativeQuery("SELECT id FROM public.roles WHERE nombre = :name")
                .setParameter("name", roleName)
                .setMaxResults(1)
                .getResultList();
        if (!ids.isEmpty()) return ids.get(0);
        Object id = entityManager.createNativeQuery("""
                INSERT INTO public.roles (
                    nombre, nombre_mostrar, redirect_after_login,
                    redirect_on_access_denied, is_active, priority)
                VALUES (:name, :displayName, '/', '/unauthorized', TRUE, :priority)
                RETURNING id
                """)
                .setParameter("name", roleName)
                .setParameter("displayName", "ROLE_ADMIN".equals(roleName) ? "Administrador" : "Usuario")
                .setParameter("priority", "ROLE_ADMIN".equals(roleName) ? 100 : 0)
                .getSingleResult();
        return id;
    }

    private void restoreProviders(long userId, List<ConfigurationBackupService.ProviderBackup> providers) {
        entityManager.createNativeQuery("DELETE FROM public.user_proveedores WHERE user_id = :userId")
                .setParameter("userId", userId)
                .executeUpdate();
        if (providers == null) return;
        Set<String> seen = new HashSet<>();
        for (ConfigurationBackupService.ProviderBackup provider : providers) {
            if (provider.providerName() == null
                    || (!"LOCAL".equals(provider.providerName()) && !"GOOGLE".equals(provider.providerName()))
                    || !seen.add(provider.providerName())) {
                throw new ConfigurationBackupCrypto.BackupException(
                        400, "El respaldo contiene un proveedor de inicio de sesión no compatible.");
            }
            List<?> providerIds = entityManager.createNativeQuery(
                            "SELECT id FROM public.proveedores WHERE nombre = :name")
                    .setParameter("name", provider.providerName())
                    .setMaxResults(1)
                    .getResultList();
            if (providerIds.isEmpty()) {
                throw new ConfigurationBackupCrypto.BackupException(
                        409, "Falta el proveedor " + provider.providerName() + " en la base de datos.");
            }
            entityManager.createNativeQuery("""
                    INSERT INTO public.user_proveedores (
                        user_id, proveedor_id, id_proveedor_externo,
                        fecha_vinculacion, ultimo_uso, activo)
                    VALUES (:userId, :providerId, :externalId, :linkedAt, :lastUsed, :active)
                    """)
                    .setParameter("userId", userId)
                    .setParameter("providerId", providerIds.get(0))
                    .setParameter("externalId", provider.externalId())
                    .setParameter("linkedAt", provider.linkedAt() == null ? LocalDateTime.now() : provider.linkedAt())
                    .setParameter("lastUsed", provider.lastUsed())
                    .setParameter("active", provider.active())
                    .executeUpdate();
        }
    }

    private void restoreSmtp(ConfigurationBackupService.SmtpBackup backup, long administratorId) {
        entityManager.createNativeQuery("DELETE FROM public.smtp_settings").executeUpdate();
        if (backup == null) return;
        String passwordCiphertext = backup.password() == null || backup.password().isEmpty()
                ? null
                : secretCipher.encrypt(backup.password());
        LocalDateTime updatedAt = backup.updatedAt() == null ? LocalDateTime.now() : backup.updatedAt();
        entityManager.createNativeQuery("""
                INSERT INTO public.smtp_settings (
                    id, sender_address, host, port, username, password_ciphertext,
                    start_tls, timeout_seconds, mock, login_mode, tls, auth_methods,
                    verification_enabled, smtp_tested, smtp_tested_at, updated_by, updated_at)
                VALUES (
                    1, :sender, :host, :port, :username, :password,
                    :startTls, :timeout, :mock, :login, :tls, :authMethods,
                    :verification, :tested, :testedAt, :updatedBy, :updatedAt)
                """)
                .setParameter("sender", backup.senderAddress())
                .setParameter("host", backup.host())
                .setParameter("port", backup.port())
                .setParameter("username", backup.username())
                .setParameter("password", passwordCiphertext)
                .setParameter("startTls", backup.startTls())
                .setParameter("timeout", backup.timeoutSeconds())
                .setParameter("mock", backup.mock())
                .setParameter("login", backup.loginMode())
                .setParameter("tls", backup.tls())
                .setParameter("authMethods", backup.authMethods())
                .setParameter("verification", backup.verificationEnabled())
                .setParameter("tested", backup.smtpTested())
                .setParameter("testedAt", backup.smtpTestedAt())
                .setParameter("updatedBy", administratorId)
                .setParameter("updatedAt", updatedAt)
                .executeUpdate();
    }

    private void restoreGoogle(ConfigurationBackupService.GoogleBackup backup, long administratorId) {
        entityManager.createNativeQuery("DELETE FROM public.google_oauth_settings").executeUpdate();
        if (backup == null) return;
        String secretCiphertext = backup.clientSecret() == null || backup.clientSecret().isEmpty()
                ? null
                : secretCipher.encrypt(backup.clientSecret());
        LocalDateTime updatedAt = backup.updatedAt() == null ? LocalDateTime.now() : backup.updatedAt();
        entityManager.createNativeQuery("""
                INSERT INTO public.google_oauth_settings (
                    id, enabled, client_id, client_secret_ciphertext, updated_by, updated_at)
                VALUES (1, :enabled, :clientId, :clientSecret, :updatedBy, :updatedAt)
                """)
                .setParameter("enabled", backup.enabled())
                .setParameter("clientId", backup.clientId())
                .setParameter("clientSecret", secretCiphertext)
                .setParameter("updatedBy", administratorId)
                .setParameter("updatedAt", updatedAt)
                .executeUpdate();
    }

    private void restoreQr(boolean enabled, long administratorId) {
        entityManager.createNativeQuery("DELETE FROM public.qr_login_settings").executeUpdate();
        entityManager.createNativeQuery("""
                INSERT INTO public.qr_login_settings (id, enabled, updated_by, updated_at)
                VALUES (1, :enabled, :updatedBy, :updatedAt)
                """)
                .setParameter("enabled", enabled)
                .setParameter("updatedBy", administratorId)
                .setParameter("updatedAt", LocalDateTime.now())
                .executeUpdate();
    }

    private void restoreFederationTables(Map<String, List<Map<String, Object>>> tables) {
        for (String table : List.of(
                "federacion_eventos_alianza_v1",
                "federacion_alianzas_v1",
                "federacion_claves_servidor",
                "federacion_servidor_endpoints",
                "federacion_enlaces",
                "federacion_servidores",
                "servidor_claves_firma",
                "perfil_servidor",
                "servidor_instancia_endpoints",
                "servidor_instancia")) {
            entityManager.createNativeQuery("DELETE FROM public." + table).executeUpdate();
        }
        for (String table : FEDERATION_IMPORT_ORDER) {
            List<Map<String, Object>> rows = tables.getOrDefault(table, List.of());
            if (rows.isEmpty()) continue;
            String json;
            try {
                json = objectMapper.writeValueAsString(rows);
            } catch (Exception exception) {
                throw new ConfigurationBackupCrypto.BackupException(
                        400, "No se pudo leer la configuración federada del respaldo.", exception);
            }
            entityManager.createNativeQuery(
                            "INSERT INTO public." + table
                                    + " SELECT * FROM jsonb_populate_recordset(NULL::public." + table
                                    + ", CAST(:rows AS jsonb))")
                    .setParameter("rows", json)
                    .executeUpdate();
        }
    }

    private void restoreProfileImage(String imageBase64) {
        if (imageBase64 == null || imageBase64.isBlank()) {
            imageStore.delete();
            return;
        }
        try {
            imageStore.restoreImage(java.util.Base64.getDecoder().decode(imageBase64));
        } catch (IllegalArgumentException exception) {
            throw new ConfigurationBackupCrypto.BackupException(
                    400, "La imagen del servidor del respaldo no es válida.", exception);
        }
    }
}
