package org.benchmark.controller.login;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;
import org.benchmark.auth.AuthService;
import org.benchmark.auth.EmailService;
import org.benchmark.auth.UserAccount;

import java.net.URLEncoder;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Base64;

@ApplicationScoped
public class AuthControllerSupport {
    private static final Logger LOG = Logger.getLogger(AuthControllerSupport.class);
    public static final long TOKEN_TTL_SECONDS = 7 * 24 * 60 * 60L;

    public record VerificationEmailResult(boolean sent, String status, String message) {
    }

    @Inject
    AuthService auth;

    @Inject
    EmailService emailService;

    @ConfigProperty(name = "auth.frontend-origin")
    String frontendOrigins;

    @ConfigProperty(name = "auth.jwt.cookie-secure")
    boolean secureCookie;

    @ConfigProperty(name = "auth.dev-expose-tokens")
    boolean exposeDevelopmentTokens;

    public Response check(HttpHeaders headers, boolean includePicture) {
        Optional<UserAccount> user = auth.currentUser(tokenFrom(headers));
        if (user.isEmpty()) {
            return Response.ok(Map.of("authenticated", false)).build();
        }
        return Response.ok(Map.of("authenticated", true, "user", auth.userDto(user.get(), includePicture))).build();
    }

    public Response resendVerification(Map<String, String> request, String requestFrontendOrigin) {
        String email = request == null ? null : request.get("email");
        try {
            String token = auth.resendVerification(email);
            UserAccount user = auth.userByEmail(email);
            VerificationEmailResult delivery =
                    sendVerification(user.email, user.username, token, auth.isAdministrator(user.id),
                            frontendOrigin(requestFrontendOrigin));
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("success", delivery.sent());
            body.put("message", delivery.message());
            body.put("emailSent", delivery.sent());
            body.put("emailStatus", delivery.status());
            if (!delivery.sent() && exposeDevelopmentTokens) {
                body.put("devToken", token);
            }
            return Response.status(delivery.sent() || exposeDevelopmentTokens ? 200 : 500)
                    .entity(body).build();
        } catch (AuthService.AuthException e) {
            return error(e.status(), e.getMessage());
        }
    }

    public VerificationEmailResult sendVerification(
            String email, String username, String token, boolean administrator, String requestFrontendOrigin) {
        try {
            emailService.sendVerification(email, username, token, administrator, requestFrontendOrigin);
            return new VerificationEmailResult(true, "sent",
                    "Correo de verificación enviado a " + email
                            + ". Abre el mensaje y sigue el enlace para activar tu cuenta. "
                            + "Si no lo ves, revisa la carpeta de spam.");
        } catch (EmailService.MailConfigurationException e) {
            LOG.error("Unable to send verification email: SMTP configuration is incomplete", e);
            return new VerificationEmailResult(false, "failed", e.getMessage());
        } catch (RuntimeException e) {
            LOG.error("Unable to send verification email", e);
            return new VerificationEmailResult(false, "unknown",
                    "SMTP no confirmó la aceptación del correo. Puede haberse enviado; revisa la bandeja de entrada y el spam antes de solicitar otro.");
        }
    }

    public Response error(int status, String message) {
        return Response.status(status).entity(Map.of("success", false, "message", message)).build();
    }

    public Response loginError(AuthService.AuthException exception, boolean includePicture) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("success", false);
        body.put("message", exception.getMessage());
        UserAccount user = exception.user();
        if (user != null) {
            Map<String, Object> dto = new LinkedHashMap<>();
            dto.put("id", user.id);
            dto.put("nombreUsuario", user.username);
            dto.put("correo", user.email);
            dto.put("nombre", user.firstName);
            dto.put("apellido", user.lastName);
            dto.put("correoVerificado", user.emailVerified);
            dto.put("roles", List.of());
            if (includePicture) {
                dto.put("picture", user.picture);
            }
            body.put("user", dto);
        }
        return Response.status(exception.status()).entity(body).build();
    }

    public Response unexpectedLoginError(RuntimeException exception) {
        LOG.error("Unexpected failure during authentication login", exception);
        Throwable cause = exception;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        String message = cause.getMessage();
        if (message == null || message.isBlank()) {
            message = exception.getClass().getSimpleName();
        }
        return error(500, message);
    }

    public String tokenFrom(HttpHeaders headers) {
        String bearer = bearerToken(headers);
        if (bearer != null) {
            return bearer;
        }
        jakarta.ws.rs.core.Cookie sessionCookie = headers.getCookies().get("LUNA_SESSION");
        if (sessionCookie != null) {
            return sessionCookie.getValue();
        }
        jakarta.ws.rs.core.Cookie legacyCookie = headers.getCookies().get("auth_token");
        return legacyCookie == null ? null : legacyCookie.getValue();
    }

    public String bearerToken(HttpHeaders headers) {
        String authorization = headers.getHeaderString(HttpHeaders.AUTHORIZATION);
        if (authorization == null || !authorization.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return null;
        }
        String token = authorization.substring(7).trim();
        return token.isEmpty() ? null : token;
    }

    public String authCookie(String token, long maxAge) {
        return "LUNA_SESSION=" + token + "; Path=/; Max-Age=" + maxAge
                + "; HttpOnly; SameSite=" + (secureCookie ? "None; Secure" : "Lax");
    }

    public String clearLegacyAuthCookie() {
        return "auth_token=; Path=/; Max-Age=0; HttpOnly; SameSite="
                + (secureCookie ? "None; Secure" : "Lax");
    }

    public String stateCookie(String state, long maxAge) {
        return "oauth_state=" + state + "; Path=/api/auth/google; Max-Age=" + maxAge
                + "; HttpOnly; SameSite=Lax" + (secureCookie ? "; Secure" : "");
    }

    public String oauthNonceCookie(String nonce, long maxAge) {
        return "oauth_nonce=" + nonce + "; Path=/api/auth/google; Max-Age=" + maxAge
                + "; HttpOnly; SameSite=Lax" + (secureCookie ? "; Secure" : "");
    }

    public String oauthFrontendCookie(String frontend, long maxAge) {
        String encodedFrontend = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(frontend.getBytes(StandardCharsets.UTF_8));
        return "oauth_frontend=" + encodedFrontend + "; Path=/api/auth/google; Max-Age=" + maxAge
                + "; HttpOnly; SameSite=Lax" + (secureCookie ? "; Secure" : "");
    }

    public boolean exposeDevelopmentTokens() {
        return exposeDevelopmentTokens;
    }

    public String frontendOrigin() {
        return frontendOrigins.split(",")[0].trim().replaceAll("/+$", "");
    }

    public String frontendOrigin(String requestedOrigin) {
        String origin = normalizeOrigin(requestedOrigin);
        if (origin != null && isTrustedFrontendOrigin(origin, frontendOrigins)) {
            return origin;
        }
        return frontendOrigin();
    }

    public String trustedFrontendOrigin(String requestedOrigin) {
        String origin = normalizeOrigin(requestedOrigin);
        return origin != null && isTrustedFrontendOrigin(origin, frontendOrigins)
                ? origin
                : null;
    }

    public String frontendOrigin(HttpHeaders headers) {
        return selectFrontendOrigin(headers.getHeaderString("Origin"),
                headers.getHeaderString("Referer"), frontendOrigins);
    }

    public String verificationFrontendOrigin(HttpHeaders headers) {
        for (String candidate : new String[]{headers.getHeaderString("Origin"),
                headers.getHeaderString("Referer")}) {
            String origin = extractOrigin(candidate);
            if (origin != null && isTrustedFrontendOrigin(origin, frontendOrigins)) {
                return origin;
            }
        }
        return frontendOrigin();
    }

    private static String normalizeOrigin(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            URI uri = URI.create(value.trim());
            String path = uri.getRawPath();
            if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                    || uri.getHost() == null || uri.getRawUserInfo() != null
                    || uri.getRawQuery() != null || uri.getRawFragment() != null
                    || uri.getPort() == 0 || uri.getPort() > 65535
                    || (path != null && !path.isEmpty() && !"/".equals(path))) {
                return null;
            }
            return extractOrigin(value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static boolean isTrustedFrontendOrigin(String origin, String allowedOrigins) {
        if (isAllowedOrigin(origin, allowedOrigins)) {
            return true;
        }

        URI candidate = URI.create(origin);
        for (String allowed : allowedOrigins.split(",")) {
            String allowedOrigin = extractOrigin(allowed);
            if (allowedOrigin == null) {
                continue;
            }
            URI configured = URI.create(allowedOrigin);
            if (candidate.getScheme().equalsIgnoreCase(configured.getScheme())
                    && candidate.getHost().equalsIgnoreCase(configured.getHost())) {
                return true;
            }
        }
        return isPrivateFrontendOrigin(candidate.getHost());
    }

    private static boolean isPrivateFrontendOrigin(String host) {
        String normalized = host.toLowerCase(Locale.ROOT);
        if ("localhost".equals(normalized) || normalized.endsWith(".localhost")
                || normalized.endsWith(".local")) {
            return true;
        }

        if (normalized.contains(":")) {
            String ipv6 = normalized.replace("[", "").replace("]", "");
            if (!ipv6.matches("[0-9a-f:]+")) {
                return false;
            }
            String firstHextet = ipv6.split(":", 2)[0];
            return "::1".equals(ipv6) || firstHextet.startsWith("fc") || firstHextet.startsWith("fd")
                    || firstHextet.startsWith("fe8") || firstHextet.startsWith("fe9")
                    || firstHextet.startsWith("fea") || firstHextet.startsWith("feb");
        }

        String[] octets = normalized.split("\\.", -1);
        if (octets.length != 4) {
            return false;
        }
        try {
            int first = Integer.parseInt(octets[0]);
            int second = Integer.parseInt(octets[1]);
            int third = Integer.parseInt(octets[2]);
            int fourth = Integer.parseInt(octets[3]);
            if (first < 0 || first > 255 || second < 0 || second > 255
                    || third < 0 || third > 255 || fourth < 0 || fourth > 255) {
                return false;
            }
            return first == 10 || first == 127 || (first == 172 && second >= 16 && second <= 31)
                    || (first == 192 && second == 168) || (first == 169 && second == 254);
        } catch (NumberFormatException e) {
            return false;
        }
    }

    static String selectFrontendOrigin(String requestOrigin, String referer, String allowedOrigins) {
        for (String candidate : new String[]{requestOrigin, referer}) {
            String origin = extractOrigin(candidate);
            if (origin != null && isAllowedOrigin(origin, allowedOrigins)) {
                return origin;
            }
        }
        return allowedOrigins.split(",")[0].trim().replaceAll("/+$", "");
    }

    private static String extractOrigin(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            URI uri = URI.create(value.trim());
            String scheme = uri.getScheme();
            if (!("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                    || uri.getHost() == null || uri.getRawUserInfo() != null
                    || uri.getPort() == 0 || uri.getPort() > 65535) {
                return null;
            }
            int port = uri.getPort();
            boolean defaultPort = port == -1
                    || ("http".equalsIgnoreCase(scheme) && port == 80)
                    || ("https".equalsIgnoreCase(scheme) && port == 443);
            return uri.getScheme().toLowerCase(java.util.Locale.ROOT) + "://"
                    + uri.getHost().toLowerCase(java.util.Locale.ROOT)
                    + (defaultPort ? "" : ":" + port);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static boolean isAllowedOrigin(String origin, String allowedOrigins) {
        for (String allowed : allowedOrigins.split(",")) {
            String allowedOrigin = extractOrigin(allowed);
            if (origin.equals(allowedOrigin)) {
                return true;
            }
        }
        return false;
    }

    public String clientIp(HttpHeaders headers) {
        String forwarded = headers.getHeaderString("X-Forwarded-For");
        return forwarded == null || forwarded.isBlank() ? "unknown" : forwarded.split(",")[0].trim();
    }

    public String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
