package org.benchmark.auth;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.transaction.Transactional;
import org.mindrot.jbcrypt.BCrypt;
import org.benchmark.identity.IdentityCrypto;
import org.benchmark.identity.UserIdentityLink;
import org.jboss.logging.Logger;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@ApplicationScoped
public class AuthService {
    private static final Logger LOG = Logger.getLogger(AuthService.class);
    private static final int MAX_FAILED_ATTEMPTS = 5;
    private static final long ACCOUNT_REGISTRATION_LOCK_ID = 0x4A43484154L;
    private static final Duration WEB_TOKEN_TTL = Duration.ofDays(7);
    private static final Duration MOBILE_TOKEN_TTL = Duration.ofDays(7);
    private static final Duration MOBILE_GOOGLE_TOKEN_TTL = Duration.ofDays(30);

    @Inject
    EntityManager entityManager;

    @Inject
    AuthTokenService tokenService;

    @Inject
    SmtpConfigurationService smtpConfiguration;

    public record LoginResult(UserAccount user, List<String> roles, String token) {
    }

    public record AuthenticationResult(UserAccount user, AuthSession session, String failureReason) {
        public boolean authenticated() {
            return user != null && session != null;
        }
    }

    public record AdministratorUser(
            long id,
            String nombre,
            String correo,
            boolean correoVerificado,
            boolean esAdministrador,
            boolean puedeBorrar,
            boolean puedeCambiarRol,
            String identityId,
            String identityRef,
            String identityStatus,
            long deviceCount,
            long activeDeviceCount,
            boolean recoveryKeyConfigured) {
    }

    private record AuthenticatedUser(UserAccount user, List<String> roles) {
    }

    public record RegistrationResult(boolean created, String message, Map<String, String> errors, String verificationToken) {
    }

    public record ResetRequestResult(String token, String error) {
    }

    @Transactional
    public LoginResult login(String email, String password, boolean mobile) {
        AuthenticatedUser authenticated = authenticateCredentials(email, password);
        return new LoginResult(authenticated.user(), authenticated.roles(),
                createSession(authenticated.user(), authenticated.roles(),
                        mobile ? MOBILE_TOKEN_TTL : WEB_TOKEN_TTL,
                        mobile ? "MOBILE" : "WEB"));
    }

    @Transactional
    public LoginResult loginWeb(String email, String password) {
        AuthenticatedUser authenticated = authenticateCredentials(email, password);
        return new LoginResult(authenticated.user(), authenticated.roles(),
                createSession(authenticated.user(), authenticated.roles(), WEB_TOKEN_TTL, "WEB"));
    }

    private AuthenticatedUser authenticateCredentials(String email, String password) {
        if (email == null || email.isBlank()) {
            throw new AuthException(400, "Email requerido");
        }
        if (password == null || password.isBlank()) {
            throw new AuthException(400, "Contraseña requerida");
        }

        UserAccount user = findByEmail(email.trim().toLowerCase());
        if (user == null || user.passwordHash == null || !matchesPassword(password, user.passwordHash)) {
            if (user != null) {
                user.failedAttempts++;
                if (user.failedAttempts >= MAX_FAILED_ATTEMPTS) {
                    user.blocked = true;
                    user.blockedAt = LocalDateTime.now();
                }
                entityManager.merge(user);
            }
            String message = user == null ? "Credenciales inválidas"
                    : user.blocked ? "Cuenta bloqueada por múltiples intentos fallidos"
                    : "Credenciales inválidas. Intentos restantes: " + (MAX_FAILED_ATTEMPTS - user.failedAttempts);
            throw new AuthException(401, message);
        }
        if (!user.enabled) {
            throw new AuthException(403, "Cuenta deshabilitada");
        }
        if (user.blocked) {
            throw new AuthException(403, "Cuenta bloqueada por múltiples intentos fallidos. Contacta al administrador.");
        }
        if (!user.emailVerified && smtpConfiguration.isEmailVerificationEnabled()) {
            throw new AuthException(403, "Por favor verifica tu correo electrónico antes de iniciar sesión", user);
        }

        if (!user.emailVerified) {
            user.emailVerified = true;
        }
        user.failedAttempts = 0;
        user.lastAccessAt = LocalDateTime.now();
        entityManager.merge(user);
        touchProvider(user.id, "LOCAL");
        List<String> roles = rolesFor(user.id);
        return new AuthenticatedUser(user, roles);
    }

    @Transactional
    public RegistrationResult register(String username, String email, String password, boolean termsAccepted) {
        Map<String, String> errors = validateRegistration(username, email, password, termsAccepted);
        if (!errors.isEmpty()) {
            return new RegistrationResult(false, "Datos de registro inválidos", errors, null);
        }
        lockAccountRegistration();
        String normalizedEmail = email.trim().toLowerCase();
        UserAccount existing = findByEmail(normalizedEmail);
        if (existing != null) {
            if (existing.emailVerified || !smtpConfiguration.isEmailVerificationEnabled()) {
                return new RegistrationResult(false, "El correo electrónico ya está registrado",
                        Map.of("email", "Este correo ya está en uso"), null);
            }
            existing.verificationToken = UUID.randomUUID().toString();
            existing.verificationExpiresAt = LocalDateTime.now().plusHours(24);
            entityManager.merge(existing);
            return new RegistrationResult(false, "Correo de verificación reenviado. Por favor verifica tu correo electrónico.",
                    Map.of(), existing.verificationToken);
        }
        if (findByUsername(username.trim()) != null) {
            return new RegistrationResult(false, "El nombre de usuario ya está en uso",
                    Map.of("username", "Este nombre de usuario ya está en uso"), null);
        }

        boolean firstUser = ((Number) entityManager.createNativeQuery("SELECT COUNT(*) FROM public.\"user\"")
                .getSingleResult()).longValue() == 0;
        boolean verificationRequired = smtpConfiguration.isEmailVerificationEnabled() && !firstUser;
        UserAccount user = new UserAccount();
        user.username = username.trim();
        user.email = normalizedEmail;
        user.passwordHash = BCrypt.hashpw(password, BCrypt.gensalt(12));
        user.emailVerified = !verificationRequired;
        user.enabled = true;
        user.blocked = false;
        user.failedAttempts = 0;
        user.verificationToken = verificationRequired ? UUID.randomUUID().toString() : null;
        user.verificationExpiresAt = verificationRequired ? LocalDateTime.now().plusHours(24) : null;
        user.createdAt = LocalDateTime.now();
        user.updatedAt = LocalDateTime.now();
        user.createdBy = "SYSTEM";
        entityManager.persist(user);
        entityManager.flush();

        assignRole(user.id, firstUser ? "ROLE_ADMIN" : "ROLE_USER");
        linkProvider(user.id, "LOCAL", null);
        return new RegistrationResult(true,
                verificationRequired
                        ? "Registro exitoso. Por favor verifica tu correo electrónico."
                        : "Registro exitoso. Ya puedes iniciar sesión.",
                Map.of(), user.verificationToken);
    }

    @Transactional
    public boolean isInitialRegistrationOpen() {
        return ((Number) entityManager.createNativeQuery("SELECT COUNT(*) FROM public.\"user\"")
                .getSingleResult()).longValue() == 0;
    }

    @Transactional
    public boolean verifyEmail(String token) {
        UserAccount user = findByVerificationToken(token);
        if (user == null || user.verificationExpiresAt == null
                || user.verificationExpiresAt.isBefore(LocalDateTime.now())) {
            return false;
        }
        user.emailVerified = true;
        user.verificationToken = null;
        user.verificationExpiresAt = null;
        entityManager.merge(user);
        return true;
    }

    @Transactional
    public String resendVerification(String email) {
        if (!smtpConfiguration.isEmailVerificationEnabled()) {
            throw new AuthException(403, "La verificación por correo está desactivada.");
        }
        if (email == null || email.isBlank()) {
            throw new AuthException(400, "Email requerido");
        }
        UserAccount user = findByEmail(email.trim().toLowerCase());
        if (user == null) {
            throw new AuthException(404, "Usuario no encontrado");
        }
        if (user.emailVerified) {
            throw new AuthException(400, "El correo ya está verificado");
        }
        user.verificationToken = UUID.randomUUID().toString();
        user.verificationExpiresAt = LocalDateTime.now().plusHours(24);
        entityManager.merge(user);
        return user.verificationToken;
    }

    @Transactional
    public ResetRequestResult createResetToken(String email, String ipAddress) {
        UserAccount user = findByEmail(email == null ? "" : email.trim().toLowerCase());
        if (user == null) {
            return new ResetRequestResult(null, "No existe una cuenta con ese correo electrónico");
        }
        if (!user.enabled || user.blocked) {
            return new ResetRequestResult(null, user.blocked
                    ? "Tu cuenta está bloqueada. Contacta al administrador para desbloquearla."
                    : "Tu cuenta está deshabilitada. Contacta al administrador para más información.");
        }
        entityManager.createQuery("DELETE FROM PasswordResetToken t WHERE t.userId = :userId")
                .setParameter("userId", user.id)
                .executeUpdate();
        PasswordResetToken token = new PasswordResetToken();
        token.userId = user.id;
        token.token = UUID.randomUUID().toString();
        token.expiresAt = LocalDateTime.now().plusHours(1);
        token.createdAt = LocalDateTime.now();
        token.ipAddress = ipAddress;
        entityManager.persist(token);
        return new ResetRequestResult(token.token, null);
    }

    @Transactional
    public boolean isResetTokenValid(String value) {
        PasswordResetToken token = findResetToken(value);
        return token != null && token.usedAt == null && token.expiresAt.isAfter(LocalDateTime.now());
    }

    @Transactional
    public boolean resetPassword(String tokenValue, String password, String confirmPassword) {
        if (!java.util.Objects.equals(password, confirmPassword)) {
            throw new AuthException(400, "Las contraseñas no coinciden");
        }
        String passwordError = passwordStrengthError(password);
        if (passwordError != null) {
            throw new AuthException(400, passwordError);
        }
        PasswordResetToken token = findResetToken(tokenValue);
        if (token == null || token.usedAt != null || !token.expiresAt.isAfter(LocalDateTime.now())) {
            return false;
        }
        UserAccount user = entityManager.find(UserAccount.class, token.userId);
        if (user == null) {
            return false;
        }
        user.passwordHash = BCrypt.hashpw(password, BCrypt.gensalt(12));
        user.updatedBy = "PASSWORD_RESET";
        user.updatedAt = LocalDateTime.now();
        entityManager.merge(user);
        token.usedAt = LocalDateTime.now();
        entityManager.merge(token);
        return true;
    }

    @Transactional
    public String setPassword(long userId, String password, String confirmPassword) {
        if (!java.util.Objects.equals(password, confirmPassword)) {
            throw new AuthException(400, "Las contraseñas no coinciden");
        }
        String passwordError = passwordStrengthError(password);
        if (passwordError != null) {
            throw new AuthException(400, passwordError);
        }
        UserAccount user = entityManager.find(UserAccount.class, userId);
        if (user == null) {
            throw new AuthException(404, "Usuario no encontrado");
        }
        user.passwordHash = BCrypt.hashpw(password, BCrypt.gensalt(12));
        user.updatedBy = "SET_PASSWORD";
        user.updatedAt = LocalDateTime.now();
        entityManager.merge(user);
        return user.email;
    }

    @Transactional
    public UserAccount googleUser(Map<String, Object> googleClaims) {
        String googleId = requiredClaim(googleClaims, "sub");
        String email = requiredClaim(googleClaims, "email").toLowerCase();
        UserAccount user = findGoogleUser(googleId);
        if (user == null) {
            user = findByEmail(email);
        }
        if (user == null) {
            lockAccountRegistration();
            user = findGoogleUser(googleId);
            if (user == null) {
                user = findByEmail(email);
            }
            if (user == null) {
                user = new UserAccount();
                user.username = availableUsername(email);
                user.email = email;
                user.emailVerified = true;
                user.enabled = true;
                user.blocked = false;
                user.failedAttempts = 0;
                user.createdAt = LocalDateTime.now();
                user.updatedAt = LocalDateTime.now();
                user.createdBy = "GOOGLE_OAUTH2";
                user.firstName = stringClaim(googleClaims, "given_name");
                user.lastName = stringClaim(googleClaims, "family_name");
                user.picture = stringClaim(googleClaims, "picture");
                entityManager.persist(user);
                entityManager.flush();
                long totalUsers = ((Number) entityManager.createNativeQuery("SELECT COUNT(*) FROM public.\"user\"")
                        .getSingleResult()).longValue();
                assignRole(user.id, totalUsers == 1 ? "ROLE_ADMIN" : "ROLE_USER");
            }
        }
        if (user != null) {
            if (!user.enabled || user.blocked) {
                throw new AuthException(403, user.blocked ? "Cuenta bloqueada" : "Cuenta deshabilitada");
            }
            user.emailVerified = true;
            if (user.firstName == null) {
                user.firstName = stringClaim(googleClaims, "given_name");
            }
            if (user.lastName == null) {
                user.lastName = stringClaim(googleClaims, "family_name");
            }
            if (user.picture == null) {
                user.picture = stringClaim(googleClaims, "picture");
            }
            entityManager.merge(user);
        }
        linkProvider(user.id, "GOOGLE", googleId);
        user.lastAccessAt = LocalDateTime.now();
        entityManager.merge(user);
        touchProvider(user.id, "GOOGLE");
        return user;
    }

    private void lockAccountRegistration() {
        entityManager.createNativeQuery("SELECT pg_advisory_xact_lock(:lockId)")
                .setParameter("lockId", ACCOUNT_REGISTRATION_LOCK_ID)
                .getSingleResult();
    }

    @Transactional
    public String createSession(UserAccount user) {
        return createSession(user, rolesFor(user.id), WEB_TOKEN_TTL, "WEB");
    }

    @Transactional
    public String createMobileSession(UserAccount user) {
        return createSession(user, rolesFor(user.id), MOBILE_GOOGLE_TOKEN_TTL, "MOBILE");
    }

    @Transactional
    public String createQrWebSession(UserAccount user, String deviceName) {
        return createSession(user, rolesFor(user.id), WEB_TOKEN_TTL, "WEB", deviceName);
    }

    @Transactional
    public Optional<AuthSession> currentSession(String token) {
        return Optional.ofNullable(authenticateSession(token).session());
    }

    @Transactional
    public Optional<AuthSession> currentSessionForUpdate(String token) {
        if (currentUser(token).isEmpty()) {
            return Optional.empty();
        }
        Optional<Map<String, Object>> claims = tokenService.verify(token);
        if (claims.isEmpty() || !(claims.get().get("jti") instanceof String sessionId)) {
            return Optional.empty();
        }
        AuthSession session = entityManager.find(
                AuthSession.class, sessionId, LockModeType.PESSIMISTIC_WRITE);
        if (session == null) {
            return Optional.empty();
        }
        entityManager.refresh(session, LockModeType.PESSIMISTIC_WRITE);
        if (session.revoked || !session.expiresAt.isAfter(LocalDateTime.now())) {
            return Optional.empty();
        }
        if (session.deviceId != null) {
            if (session.identityId == null) {
                return Optional.empty();
            }
            List<?> activeDevice = entityManager.createNativeQuery(
                            "SELECT identidad_id FROM public.identidad_dispositivos "
                                    + "WHERE dispositivo_id = :deviceId AND estado = 'ACTIVE' FOR UPDATE")
                    .setParameter("deviceId", session.deviceId)
                    .getResultList();
            if (activeDevice.isEmpty()
                    || !session.identityId.toString().equals(activeDevice.get(0).toString())) {
                return Optional.empty();
            }
        }
        return Optional.of(session);
    }

    @Transactional
    public String bindCurrentSessionToDevice(
            String token,
            UserAccount user,
            UUID identityId,
            UUID deviceId) {
        Optional<Map<String, Object>> verified = tokenService.verify(token);
        if (verified.isEmpty() || !(verified.get().get("jti") instanceof String sessionId)) {
            throw new AuthException(401, "La sesión no es válida");
        }
        AuthSession current = entityManager.find(AuthSession.class, sessionId, LockModeType.PESSIMISTIC_WRITE);
        LocalDateTime now = LocalDateTime.now();
        if (current == null || !current.userId.equals(user.id) || current.revoked
                || !current.expiresAt.isAfter(now)) {
            throw new AuthException(401, "La sesión no está activa");
        }
        if (current.identityId != null && !current.identityId.equals(identityId)) {
            throw new AuthException(403, "La sesión pertenece a otra identidad");
        }
        UserIdentityLink link = entityManager.find(UserIdentityLink.class, user.id);
        if (link == null || !link.identityId.equals(identityId)) {
            throw new AuthException(403, "La identidad no está vinculada a esta cuenta");
        }
        List<?> activeDevice = entityManager.createNativeQuery(
                        "SELECT identidad_id FROM public.identidad_dispositivos "
                                + "WHERE dispositivo_id = :deviceId AND estado = 'ACTIVE'")
                .setParameter("deviceId", deviceId)
                .getResultList();
        if (activeDevice.isEmpty() || !identityId.toString().equals(activeDevice.get(0).toString())) {
            throw new AuthException(403, "El dispositivo no está autorizado para esta identidad");
        }
        if (deviceId.equals(current.deviceId) && identityId.equals(current.identityId)) {
            return token;
        }

        Duration remaining = Duration.between(now, current.expiresAt);
        if (remaining.isZero() || remaining.isNegative()) {
            throw new AuthException(401, "La sesión expiró");
        }
        current.revoked = true;
        entityManager.merge(current);
        return createSession(
                user,
                rolesFor(user.id),
                remaining,
                current.deviceType == null ? "MOBILE" : current.deviceType,
                current.deviceName,
                deviceId);
    }

    @Transactional
    public boolean isMobileSession(String token) {
        Optional<Map<String, Object>> claims = tokenService.verify(token);
        if (claims.isEmpty() || !"MOBILE".equals(claims.get().get("client_type"))) {
            return false;
        }
        Object jti = claims.get().get("jti");
        if (!(jti instanceof String sessionId)) {
            return false;
        }
        AuthSession session = entityManager.find(AuthSession.class, sessionId);
        return session != null && !session.revoked && "MOBILE".equals(session.deviceType)
                && session.expiresAt.isAfter(LocalDateTime.now());
    }

    public String sessionIdFromToken(String token) {
        if (token == null || token.isBlank()) return null;
        return tokenService.verify(token)
                .map(claims -> claims.get("jti") instanceof String sessionId ? sessionId : null)
                .orElse(null);
    }

    @Transactional
    public String reissueSessionToken(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) return null;
        AuthSession session = entityManager.find(AuthSession.class, sessionId);
        if (session == null || session.revoked
                || !session.expiresAt.isAfter(LocalDateTime.now())
                || !"WEB".equals(session.deviceType)) {
            return null;
        }
        UserAccount user = entityManager.find(UserAccount.class, session.userId);
        if (user == null || !user.enabled || user.blocked || !user.emailVerified) {
            return null;
        }

        Instant now = Instant.now();
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("iss", tokenService.issuer());
        claims.put("sub", session.identityId == null
                ? user.id.toString()
                : session.identityId.toString());
        claims.put("account_id", user.id.toString());
        claims.put("aud", session.identityId == null ? "jchat-migration" : "jchat-api");
        claims.put("email", user.email);
        claims.put("groups", rolesFor(user.id));
        claims.put("typ", "access");
        claims.put("client_type", "WEB");
        claims.put("iat", now.getEpochSecond());
        claims.put("exp", session.expiresAt.atZone(java.time.ZoneOffset.UTC).toEpochSecond());
        claims.put("jti", session.id);
        return tokenService.sign(claims);
    }

    @Transactional
    public List<Map<String, Object>> linkedDevices(String token) {
        UserAccount user = currentUser(token)
                .orElseThrow(() -> new AuthException(401, "Autenticación requerida"));
        String currentSessionId = tokenService.verify(token)
                .map(claims -> claims.get("jti") instanceof String value ? value : null)
                .orElse(null);
        List<AuthSession> sessions = entityManager.createQuery(
                        "FROM AuthSession s WHERE s.userId = :userId AND s.revoked = false "
                                + "AND s.expiresAt > :now ORDER BY s.createdAt DESC",
                        AuthSession.class)
                .setParameter("userId", user.id)
                .setParameter("now", LocalDateTime.now())
                .getResultList();
        return sessions.stream().map(session -> Map.<String, Object>of(
                "sessionId", session.id,
                "deviceName", session.deviceName == null
                        ? ("MOBILE".equals(session.deviceType) ? "Dispositivo móvil" : "Navegador web")
                        : session.deviceName,
                "deviceType", session.deviceType == null ? "UNKNOWN" : session.deviceType,
                "createdAt", session.createdAt.toString(),
                "current", session.id.equals(currentSessionId))).toList();
    }

    @Transactional
    public void revokeLinkedDevice(String token, String sessionId) {
        UserAccount user = currentUser(token)
                .orElseThrow(() -> new AuthException(401, "Autenticación requerida"));
        AuthSession session = entityManager.find(AuthSession.class, sessionId);
        if (session == null || !session.userId.equals(user.id)) {
            throw new AuthException(404, "Dispositivo vinculado no encontrado");
        }
        session.revoked = true;
        entityManager.merge(session);
    }

    @Transactional
    public int revokeSessionsForDevice(Long userId, UUID deviceId) {
        if (userId == null || deviceId == null) return 0;
        return entityManager.createQuery(
                        "UPDATE AuthSession s SET s.revoked = true "
                                + "WHERE s.userId = :userId AND s.deviceId = :deviceId")
                .setParameter("userId", userId)
                .setParameter("deviceId", deviceId)
                .executeUpdate();
    }

    @Transactional
    public Optional<UserAccount> currentUser(String token) {
        return Optional.ofNullable(authenticateSession(token).user());
    }

    @Transactional
    public AuthenticationResult authenticateSession(String token) {
        AuthenticationResult result = validateSession(token);
        if (!result.authenticated() && token != null && !token.isBlank()) {
            LOG.warnf("Authentication rejected: reason=%s", result.failureReason());
        }
        return result;
    }

    private AuthenticationResult validateSession(String token) {
        AuthTokenService.VerificationResult verification = tokenService.verifyDetailed(token);
        if (!verification.verified()) {
            return rejected(verification.failureReason());
        }
        Map<String, Object> claims = verification.claims();
        if (!"access".equals(claims.get("typ")) || !(claims.get("sub") instanceof String subject)
                || !(claims.get("jti") instanceof String jti)) {
            return rejected("token_claims_invalid");
        }
        Long accountId = numericClaim(claims.get("account_id"));
        long userId;
        try {
            userId = accountId == null ? Long.parseLong(subject) : accountId;
        } catch (NumberFormatException e) {
            return rejected("token_subject_invalid");
        }
        String audience = claims.get("aud") instanceof String value ? value : null;
        if (accountId != null && isUuid(subject)) {
            if (!"jchat-api".equals(audience)) {
                return rejected("token_audience_invalid");
            }
        } else if (accountId != null && !"jchat-migration".equals(audience)) {
            return rejected("token_audience_invalid");
        }
        AuthSession session = entityManager.find(AuthSession.class, jti);
        if (session == null) {
            return rejected("session_missing");
        }
        if (session.revoked) {
            return rejected("session_revoked");
        }
        if (!session.expiresAt.isAfter(LocalDateTime.now())) {
            return rejected("session_expired");
        }
        if (session.userId == null || !session.userId.equals(userId)) {
            return rejected("session_account_mismatch");
        }
        if (session.deviceId != null) {
            if (session.identityId == null) {
                return rejected("session_device_mismatch");
            }
            List<?> deviceRows = entityManager.createNativeQuery(
                            "SELECT identidad_id, estado FROM public.identidad_dispositivos "
                                    + "WHERE dispositivo_id = :deviceId")
                    .setParameter("deviceId", session.deviceId)
                    .getResultList();
            if (deviceRows.isEmpty()) {
                return rejected("device_missing");
            }
            Object row = deviceRows.get(0);
            if (!(row instanceof Object[] values) || values.length < 2) {
                return rejected("device_state_unavailable");
            }
            String deviceIdentityId = values[0] == null ? null : values[0].toString();
            String deviceStatus = values[1] == null ? null : values[1].toString();
            if ("REVOKED".equals(deviceStatus)) {
                return rejected("device_revoked");
            }
            if (!"ACTIVE".equals(deviceStatus)) {
                return rejected("device_inactive");
            }
            if (!session.identityId.toString().equals(deviceIdentityId)) {
                return rejected("session_device_mismatch");
            }
        }
        if (session.identityId != null && !session.identityId.toString().equals(subject)) {
            return rejected("session_identity_mismatch");
        }
        UserAccount user = entityManager.find(UserAccount.class, userId);
        if (user == null) {
            return rejected("account_missing");
        }
        if (!user.enabled) {
            return rejected("account_disabled");
        }
        if (user.blocked) {
            return rejected("account_blocked");
        }
        if (accountId != null && isUuid(subject)) {
            UserIdentityLink link = entityManager.find(UserIdentityLink.class, user.id);
            if (link == null || !link.identityId.toString().equals(subject)) {
                return rejected("identity_link_mismatch");
            }
        } else if (accountId != null && !Long.toString(userId).equals(subject)) {
            return rejected("token_account_mismatch");
        }
        return new AuthenticationResult(user, session, null);
    }

    private static AuthenticationResult rejected(String reason) {
        return new AuthenticationResult(null, null, reason == null ? "token_invalid" : reason);
    }

    @Transactional
    public void revoke(String token) {
        Optional<Map<String, Object>> verified = tokenService.verify(token);
        if (verified.isEmpty()) {
            return;
        }
        verified.ifPresent(claims -> {
            Object jti = claims.get("jti");
            if (jti instanceof String id) {
                AuthSession session = entityManager.find(AuthSession.class, id);
                if (session != null) {
                    session.revoked = true;
                    entityManager.merge(session);
                }
            }
        });
    }

    @Transactional
    public UserAccount userById(long id) {
        return entityManager.find(UserAccount.class, id);
    }

    @Transactional
    public UserAccount userByEmail(String email) {
        return findByEmail(email.trim().toLowerCase());
    }

    @Transactional
    public List<String> rolesFor(long userId) {
        return roleNamesFor(userId, false);
    }

    @Transactional
    public boolean isAdministrator(long userId) {
        return rolesFor(userId).contains("ROLE_ADMIN");
    }

    @Transactional
    public List<AdministratorUser> administratorUsers(long currentAdministratorId) {
        Set<Long> administratorIds = administratorIds();
        Map<Long, IdentitySummary> identitySummaries = identitySummaries();
        return entityManager.createQuery(
                        "FROM UserAccount u ORDER BY u.createdAt DESC, u.id DESC",
                        UserAccount.class)
                .getResultList()
                .stream()
                .map(user -> {
                    String name = Stream.of(user.firstName, user.lastName)
                            .filter(value -> value != null && !value.isBlank())
                            .map(String::trim)
                            .collect(Collectors.joining(" "));
                    if (name.isBlank()) {
                        name = user.username;
                    }
                    IdentitySummary summary = identitySummaries.getOrDefault(
                            user.id,
                            IdentitySummary.empty());
                    boolean canDelete = !user.id.equals(currentAdministratorId)
                            && (!administratorIds.contains(user.id) || administratorIds.size() > 1);
                    return new AdministratorUser(
                            user.id,
                            name,
                            user.email,
                            user.emailVerified,
                            administratorIds.contains(user.id),
                            canDelete,
                            !user.id.equals(currentAdministratorId),
                            summary.identityId(),
                            summary.identityRef(),
                            summary.identityStatus(),
                            summary.deviceCount(),
                            summary.activeDeviceCount(),
                            summary.recoveryKeyConfigured());
                })
                .toList();
    }

    private Map<Long, IdentitySummary> identitySummaries() {
        @SuppressWarnings("unchecked")
        List<Object[]> rows = entityManager.createNativeQuery("""
                        SELECT u.id,
                               i.identidad_id,
                               i.clave_publica_identidad,
                               i.estado,
                               COALESCE(d.device_count, 0),
                               COALESCE(d.active_device_count, 0),
                               COALESCE(r.recovery_key_configured, FALSE)
                        FROM "user" u
                        LEFT JOIN vinculos_cuenta_identidad l ON l.user_id = u.id
                        LEFT JOIN identidades i ON i.identidad_id = l.identidad_id
                        LEFT JOIN (
                            SELECT identidad_id,
                                   COUNT(*) AS device_count,
                                   COUNT(*) FILTER (WHERE estado = 'ACTIVE') AS active_device_count
                            FROM identidad_dispositivos
                            GROUP BY identidad_id
                        ) d ON d.identidad_id = i.identidad_id
                        LEFT JOIN (
                            SELECT identidad_id, TRUE AS recovery_key_configured
                            FROM identidad_claves_recuperacion
                            WHERE estado = 'ACTIVE'
                        ) r ON r.identidad_id = i.identidad_id
                        """)
                .getResultList();

        return rows.stream()
                .filter(row -> row[1] != null)
                .collect(Collectors.toMap(
                        row -> ((Number) row[0]).longValue(),
                        row -> {
                            UUID identityId = (UUID) row[1];
                            String identityRef;
                            try {
                                identityRef = IdentityCrypto.identityRef((byte[]) row[2]);
                            } catch (Exception exception) {
                                throw new IllegalStateException(
                                        "No se pudo calcular la referencia global de la identidad.",
                                        exception);
                            }
                            return new IdentitySummary(
                                    identityId.toString(),
                                    identityRef,
                                    (String) row[3],
                                    ((Number) row[4]).longValue(),
                                    ((Number) row[5]).longValue(),
                                    (Boolean) row[6]);
                        }));
    }

    private record IdentitySummary(
            String identityId,
            String identityRef,
            String identityStatus,
            long deviceCount,
            long activeDeviceCount,
            boolean recoveryKeyConfigured) {
        private static IdentitySummary empty() {
            return new IdentitySummary(null, null, null, 0, 0, false);
        }
    }

    @Transactional
    public boolean deleteUserIdentity(long targetUserId) {
        UserIdentityLink identityLink = entityManager.find(UserIdentityLink.class, targetUserId);
        if (identityLink == null) {
            return false;
        }

        UUID identityId = identityLink.identityId;
        entityManager.createNativeQuery(
                        "DELETE FROM identidad_eventos_recuperacion WHERE identidad_id = :identityId")
                .setParameter("identityId", identityId)
                .executeUpdate();
        entityManager.createNativeQuery(
                        "DELETE FROM identidad_claves_recuperacion WHERE identidad_id = :identityId")
                .setParameter("identityId", identityId)
                .executeUpdate();
        entityManager.createNativeQuery(
                        "UPDATE auth_sessions SET revoked = TRUE WHERE user_id = :userId")
                .setParameter("userId", targetUserId)
                .executeUpdate();
        entityManager.createNativeQuery(
                        "DELETE FROM identidades WHERE identidad_id = :identityId")
                .setParameter("identityId", identityId)
                .executeUpdate();
        return true;
    }

    @Transactional
    public boolean deleteRegisteredUser(long currentAdministratorId, long targetUserId) {
        entityManager.createNativeQuery("SELECT pg_advisory_xact_lock(:lockId)")
                .setParameter("lockId", ACCOUNT_REGISTRATION_LOCK_ID)
                .getSingleResult();

        UserAccount target = entityManager.find(UserAccount.class, targetUserId);
        if (target == null) {
            return false;
        }
        if (target.id.equals(currentAdministratorId)) {
            throw new AuthException(409, "No puedes borrar tu propia cuenta de administrador.");
        }

        Set<Long> administratorIds = administratorIds();
        if (administratorIds.contains(target.id) && administratorIds.size() <= 1) {
            throw new AuthException(409, "No puedes borrar al único administrador.");
        }

        UserIdentityLink identityLink = entityManager.find(UserIdentityLink.class, targetUserId);
        UUID identityId = identityLink == null ? null : identityLink.identityId;
        entityManager.remove(target);
        entityManager.flush();
        if (identityId != null) {
            entityManager.createNativeQuery("DELETE FROM identidades WHERE identidad_id = :identityId")
                    .setParameter("identityId", identityId)
                    .executeUpdate();
        }
        return true;
    }

    @Transactional
    public boolean changeRegisteredUserRole(
            long currentAdministratorId,
            long targetUserId,
            String targetRole) {
        entityManager.createNativeQuery("SELECT pg_advisory_xact_lock(:lockId)")
                .setParameter("lockId", ACCOUNT_REGISTRATION_LOCK_ID)
                .getSingleResult();
        if (!isAdministrator(currentAdministratorId)) {
            throw new AuthException(403, "Solo un administrador puede cambiar roles.");
        }
        if (!"ROLE_ADMIN".equals(targetRole) && !"ROLE_USER".equals(targetRole)) {
            throw new AuthException(400, "El rol solicitado no es válido.");
        }

        UserAccount target = entityManager.find(UserAccount.class, targetUserId);
        if (target == null) {
            return false;
        }
        Set<Long> administratorIds = administratorIds();
        if ("ROLE_USER".equals(targetRole) && target.id.equals(currentAdministratorId)) {
            throw new AuthException(409, "No puedes cambiar tu propio rol de administrador.");
        }
        if ("ROLE_USER".equals(targetRole)
                && administratorIds.contains(targetUserId)
                && administratorIds.size() <= 1) {
            throw new AuthException(409, "No puedes quitar el rol al único administrador.");
        }

        List<?> activeRole = entityManager.createNativeQuery(
                        "SELECT id FROM roles WHERE nombre = :name "
                                + "AND COALESCE(is_active, TRUE) = TRUE")
                .setParameter("name", targetRole)
                .setMaxResults(1)
                .getResultList();
        if (activeRole.isEmpty()) {
            throw new AuthException(409, "El rol solicitado no está habilitado.");
        }

        entityManager.createNativeQuery("DELETE FROM user_roles WHERE user_id = :userId")
                .setParameter("userId", targetUserId)
                .executeUpdate();
        assignRole(targetUserId, targetRole);
        return true;
    }

    private Set<Long> administratorIds() {
        List<?> ids = entityManager.createNativeQuery(
                        "SELECT DISTINCT ur.user_id FROM user_roles ur "
                                + "JOIN roles r ON r.id = ur.role_id "
                                + "WHERE r.nombre = 'ROLE_ADMIN' AND COALESCE(r.is_active, TRUE) = TRUE")
                .getResultList();
        Set<Long> administratorIds = new HashSet<>();
        for (Object id : ids) {
            administratorIds.add(((Number) id).longValue());
        }
        return administratorIds;
    }

    private List<String> roleNamesFor(long userId, boolean displayNames) {
        String roleColumn = displayNames ? "r.nombre_mostrar" : "r.nombre";
        @SuppressWarnings("unchecked")
        List<String> roles = entityManager.createNativeQuery(
                        "SELECT " + roleColumn + " FROM roles r JOIN user_roles ur ON ur.role_id = r.id " +
                                "WHERE ur.user_id = :userId AND COALESCE(r.is_active, TRUE) = TRUE ORDER BY r.priority DESC")
                .setParameter("userId", userId)
                .getResultList();
        return roles;
    }

    @Transactional
    public Map<String, Object> userDto(UserAccount user, boolean includePicture) {
        Map<String, Object> dto = new LinkedHashMap<>();
        dto.put("id", user.id);
        dto.put("nombreUsuario", user.username);
        dto.put("correo", user.email);
        dto.put("nombre", user.firstName);
        dto.put("apellido", user.lastName);
        dto.put("correoVerificado", user.emailVerified);
        dto.put("roles", roleNamesFor(user.id, false));
        if (includePicture) {
            dto.put("picture", user.picture);
        }
        return dto;
    }

    @Transactional
    public String redirectFor(long userId, String appSlug) {
        if (appSlug != null && !appSlug.isBlank()) {
            List<?> applications = entityManager.createNativeQuery(
                            "SELECT id_applications, config_json ->> 'defaultRedirect' FROM applications WHERE slug = :slug AND activo = TRUE")
                    .setParameter("slug", appSlug)
                    .setMaxResults(1)
                    .getResultList();
            if (!applications.isEmpty()) {
                Object[] application = (Object[]) applications.get(0);
                long applicationId = ((Number) application[0]).longValue();
                String redirect = highestPriorityRedirect(userId, applicationId);
                if (redirect != null) {
                    return redirect;
                }
                if (application[1] instanceof String configured && !configured.isBlank()) {
                    return configured;
                }
            }
        }
        String globalRedirect = highestPriorityRedirect(userId, null);
        if (globalRedirect != null) {
            return globalRedirect;
        }
        String fallback = highestPriorityRedirectAny(userId);
        return fallback == null ? "/" : fallback;
    }

    private String createSession(UserAccount user, List<String> roles, Duration ttl, String clientType) {
        return createSession(user, roles, ttl, clientType, null, null);
    }

    private String createSession(UserAccount user, List<String> roles, Duration ttl, String clientType,
                                 String requestedDeviceName) {
        return createSession(user, roles, ttl, clientType, requestedDeviceName, null);
    }

    private String createSession(UserAccount user, List<String> roles, Duration ttl, String clientType,
                                 String requestedDeviceName, UUID deviceId) {
        Instant now = Instant.now();
        Instant expiry = now.plus(ttl);
        String jti = UUID.randomUUID().toString();
        UserIdentityLink identityLink = entityManager.find(UserIdentityLink.class, user.id);
        entityManager.createQuery("DELETE FROM AuthSession s WHERE s.expiresAt < :now")
                .setParameter("now", LocalDateTime.now())
                .executeUpdate();
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("iss", tokenService.issuer());
        claims.put("sub", identityLink == null ? user.id.toString() : identityLink.identityId.toString());
        claims.put("account_id", user.id.toString());
        claims.put("aud", identityLink == null ? "jchat-migration" : "jchat-api");
        claims.put("email", user.email);
        claims.put("groups", roles);
        claims.put("typ", "access");
        claims.put("client_type", clientType);
        claims.put("iat", now.getEpochSecond());
        claims.put("exp", expiry.getEpochSecond());
        claims.put("jti", jti);

        AuthSession session = new AuthSession();
        session.id = jti;
        session.userId = user.id;
        session.identityId = identityLink == null ? null : identityLink.identityId;
        session.deviceId = deviceId;
        session.expiresAt = LocalDateTime.now().plus(ttl);
        session.revoked = false;
        session.deviceType = clientType;
        session.deviceName = requestedDeviceName == null || requestedDeviceName.isBlank()
                ? "MOBILE".equals(clientType) ? "Dispositivo móvil" : "Navegador web"
                : requestedDeviceName;
        session.createdAt = LocalDateTime.now();
        entityManager.persist(session);
        return tokenService.sign(claims);
    }

    private static Long numericClaim(Object claim) {
        if (claim instanceof Number number) {
            return number.longValue();
        }
        if (claim instanceof String value) {
            try {
                return Long.parseLong(value);
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static boolean isUuid(String value) {
        try {
            UUID.fromString(value);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private UserAccount findByEmail(String email) {
        return entityManager.createQuery("FROM UserAccount u WHERE LOWER(u.email) = :email", UserAccount.class)
                .setParameter("email", email)
                .getResultStream()
                .findFirst()
                .orElse(null);
    }

    private UserAccount findByUsername(String username) {
        return entityManager.createQuery("FROM UserAccount u WHERE u.username = :username", UserAccount.class)
                .setParameter("username", username)
                .getResultStream()
                .findFirst()
                .orElse(null);
    }

    private UserAccount findByVerificationToken(String token) {
        return entityManager.createQuery("FROM UserAccount u WHERE u.verificationToken = :token", UserAccount.class)
                .setParameter("token", token)
                .getResultStream()
                .findFirst()
                .orElse(null);
    }

    private PasswordResetToken findResetToken(String token) {
        if (token == null) {
            return null;
        }
        return entityManager.createQuery("FROM PasswordResetToken t WHERE t.token = :token", PasswordResetToken.class)
                .setParameter("token", token)
                .getResultStream()
                .findFirst()
                .orElse(null);
    }

    private UserAccount findGoogleUser(String googleId) {
        List<?> ids = entityManager.createNativeQuery(
                        "SELECT u.id FROM public.\"user\" u JOIN user_proveedores up ON up.user_id = u.id " +
                                "JOIN proveedores p ON p.id = up.proveedor_id " +
                                "WHERE p.nombre = 'GOOGLE' AND up.id_proveedor_externo = :googleId AND up.activo = TRUE")
                .setParameter("googleId", googleId)
                .setMaxResults(1)
                .getResultList();
        return ids.isEmpty() ? null : entityManager.find(UserAccount.class, ((Number) ids.get(0)).longValue());
    }

    private String availableUsername(String email) {
        String base = email.substring(0, email.indexOf('@')).replaceAll("[^A-Za-z0-9_]", "_");
        if (base.length() < 3) {
            base = "user_" + base;
        }
        if (base.length() > 45) {
            base = base.substring(0, 45);
        }
        String candidate = base;
        int suffix = 1;
        while (findByUsername(candidate) != null) {
            candidate = base + "_" + suffix++;
        }
        return candidate;
    }

    private void assignRole(long userId, String roleName) {
        List<?> roleIds = entityManager.createNativeQuery("SELECT id FROM roles WHERE nombre = :name")
                .setParameter("name", roleName)
                .setMaxResults(1)
                .getResultList();
        Object roleId;
        if (roleIds.isEmpty()) {
            LocalDateTime now = LocalDateTime.now();
            roleId = entityManager.createNativeQuery(
                            "INSERT INTO roles (nombre, nombre_mostrar, redirect_after_login, redirect_on_access_denied, is_active, priority, created_at, updated_at, fecha_creacion, fecha_actualizacion) " +
                                    "VALUES (:name, :displayName, '/', '/unauthorized', TRUE, :priority, :now, :now, :now, :now) RETURNING id")
                    .setParameter("name", roleName)
                    .setParameter("displayName", roleName.equals("ROLE_ADMIN") ? "Administrador" : "Usuario")
                    .setParameter("priority", roleName.equals("ROLE_ADMIN") ? 100 : 0)
                    .setParameter("now", now)
                    .getSingleResult();
        } else {
            roleId = roleIds.get(0);
        }
        entityManager.createNativeQuery(
                        "INSERT INTO user_roles (user_id, role_id) VALUES (:userId, :roleId) ON CONFLICT DO NOTHING")
                .setParameter("userId", userId)
                .setParameter("roleId", roleId)
                .executeUpdate();
    }

    private void linkProvider(long userId, String providerName, String externalId) {
        List<?> providerIds = entityManager.createNativeQuery("SELECT id FROM proveedores WHERE nombre = :name AND habilitado = TRUE")
                .setParameter("name", providerName)
                .setMaxResults(1)
                .getResultList();
        if (providerIds.isEmpty()) {
            throw new IllegalStateException("Proveedor " + providerName + " no encontrado o deshabilitado en la base de datos");
        }
        entityManager.createNativeQuery(
                        "INSERT INTO user_proveedores (user_id, proveedor_id, id_proveedor_externo, fecha_vinculacion, ultimo_uso, activo) " +
                                "VALUES (:userId, :providerId, :externalId, :now, :now, TRUE) " +
                                "ON CONFLICT (user_id, proveedor_id) DO UPDATE SET id_proveedor_externo = EXCLUDED.id_proveedor_externo, ultimo_uso = EXCLUDED.ultimo_uso, activo = TRUE")
                .setParameter("userId", userId)
                .setParameter("providerId", providerIds.get(0))
                .setParameter("externalId", externalId)
                .setParameter("now", LocalDateTime.now())
                .executeUpdate();
    }

    private void touchProvider(long userId, String providerName) {
        entityManager.createNativeQuery(
                        "UPDATE user_proveedores SET ultimo_uso = :now " +
                                "WHERE user_id = :userId AND proveedor_id = " +
                                "(SELECT id FROM proveedores WHERE nombre = :providerName)")
                .setParameter("now", LocalDateTime.now())
                .setParameter("userId", userId)
                .setParameter("providerName", providerName)
                .executeUpdate();
    }

    private String highestPriorityRedirect(long userId, Long applicationId) {
        String applicationCondition = applicationId == null
                ? "r.applications_id IS NULL"
                : "r.applications_id = :applicationId";
        jakarta.persistence.Query query = entityManager.createNativeQuery(
                "SELECT r.redirect_after_login FROM roles r JOIN user_roles ur ON ur.role_id = r.id " +
                        "WHERE ur.user_id = :userId AND COALESCE(r.is_active, TRUE) = TRUE AND " +
                        applicationCondition + " ORDER BY r.priority DESC");
        query.setParameter("userId", userId);
        if (applicationId != null) {
            query.setParameter("applicationId", applicationId);
        }
        query.setMaxResults(1);
        List<?> redirects = query.getResultList();
        return redirects.isEmpty() ? null : (String) redirects.get(0);
    }

    private String highestPriorityRedirectAny(long userId) {
        List<?> redirects = entityManager.createNativeQuery(
                        "SELECT r.redirect_after_login FROM roles r JOIN user_roles ur ON ur.role_id = r.id " +
                                "WHERE ur.user_id = :userId AND COALESCE(r.is_active, TRUE) = TRUE ORDER BY r.priority DESC")
                .setParameter("userId", userId)
                .setMaxResults(1)
                .getResultList();
        return redirects.isEmpty() ? null : (String) redirects.get(0);
    }

    private Map<String, String> validateRegistration(String username, String email, String password, boolean termsAccepted) {
        Map<String, String> errors = new LinkedHashMap<>();
        if (username == null || username.isBlank()) {
            errors.put("username", "El nombre de usuario es requerido");
        } else if (username.length() < 3) {
            errors.put("username", "El nombre de usuario debe tener al menos 3 caracteres");
        } else if (username.length() > 50) {
            errors.put("username", "El nombre de usuario no puede tener más de 50 caracteres");
        } else if (!username.matches("^[a-zA-Z0-9_]+$")) {
            errors.put("username", "El nombre de usuario solo puede contener letras, números y guiones bajos");
        }
        if (email == null || email.isBlank()) {
            errors.put("email", "El correo electrónico es requerido");
        } else if (!email.matches("^[A-Za-z0-9+_.-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$")) {
            errors.put("email", "El correo electrónico no es válido");
        }
        if (password == null || password.isBlank()) {
            errors.put("password", "La contraseña es requerida");
        } else if (password.length() < 6) {
            errors.put("password", "La contraseña debe tener al menos 6 caracteres");
        } else if (password.length() > 100) {
            errors.put("password", "La contraseña no puede tener más de 100 caracteres");
        }
        if (!termsAccepted) {
            errors.put("terms", "Debes aceptar los términos y condiciones");
        }
        return errors;
    }

    private String passwordStrengthError(String password) {
        if (password == null || password.length() < 8) {
            return "La contraseña debe tener al menos 8 caracteres";
        }
        if (password.length() > 100) {
            return "La contraseña no puede tener más de 100 caracteres";
        }
        if (password.chars().noneMatch(Character::isUpperCase)) {
            return "La contraseña debe contener al menos una letra mayúscula";
        }
        if (password.chars().noneMatch(Character::isLowerCase)) {
            return "La contraseña debe contener al menos una letra minúscula";
        }
        if (password.chars().noneMatch(Character::isDigit)) {
            return "La contraseña debe contener al menos un número";
        }
        if (password.chars().noneMatch(c -> !Character.isLetterOrDigit(c))) {
            return "La contraseña debe contener al menos un carácter especial (@, #, $, %, &, etc.)";
        }
        return null;
    }

    private boolean matchesPassword(String password, String hash) {
        try {
            return BCrypt.checkpw(password, hash);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private String requiredClaim(Map<String, Object> claims, String name) {
        String value = stringClaim(claims, name);
        if (value == null || value.isBlank()) {
            throw new AuthException(400, "No se pudo obtener " + name + " de Google");
        }
        return value;
    }

    private String stringClaim(Map<String, Object> claims, String name) {
        Object value = claims.get(name);
        return value instanceof String text ? text : null;
    }

    public static final class AuthException extends RuntimeException {
        private final int status;
        private final UserAccount user;

        public AuthException(int status, String message) {
            this(status, message, null);
        }

        public AuthException(int status, String message, UserAccount user) {
            super(message);
            this.status = status;
            this.user = user;
        }

        public int status() {
            return status;
        }

        public UserAccount user() {
            return user;
        }
    }
}
