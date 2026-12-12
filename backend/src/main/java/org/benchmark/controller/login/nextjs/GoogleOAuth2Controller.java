package org.benchmark.controller.login.nextjs;

import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import io.smallrye.common.annotation.Blocking;
import org.jboss.logging.Logger;
import org.benchmark.auth.AuthService;
import org.benchmark.auth.GoogleIdentityClient;
import org.benchmark.auth.GoogleOAuthConfigurationService;
import org.benchmark.auth.UserAccount;
import org.benchmark.controller.login.AuthControllerSupport;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Map;

@Path("/api/auth/google")
public class GoogleOAuth2Controller {
    private static final Logger LOG = Logger.getLogger(GoogleOAuth2Controller.class);
    private static final String CALLBACK_PATH = "/api/auth/google/callback";
    private static final SecureRandom RANDOM = new SecureRandom();

    @Inject
    AuthService auth;

    @Inject
    GoogleIdentityClient googleClient;

    @Inject
    AuthControllerSupport support;

    @Inject
    GoogleOAuthConfigurationService googleConfiguration;

    @ConfigProperty(name = "auth.frontend-origin")
    String frontendOrigins;

    @POST
    @Path("/prepare")
    public Response prepareOAuth2Login(Map<String, Object> deviceData) {
        return Response.ok(Map.of("success", true, "message", "Información del dispositivo recibida")).build();
    }

    @GET
    @Path("/redirect")
    @Blocking
    public Response getGoogleAuthUrl(@QueryParam("frontend_url") String frontendUrl) {
        if (!isAllowedFrontend(frontendUrl)) {
            return support.error(400, "Frontend URL no permitida");
        }
        GoogleOAuthConfigurationService.SettingsView settings = googleConfiguration.getSettings();
        if (!settings.enabled()) {
            return support.error(503, "Google OAuth no está configurado");
        }
        String frontend = normalizeFrontend(frontendUrl);
        String state = newRandomToken();
        String nonce = newRandomToken();
        String redirectUri = frontend + CALLBACK_PATH;
        String authUrl = "https://accounts.google.com/o/oauth2/v2/auth"
                + "?client_id=" + support.encode(settings.clientId())
                + "&redirect_uri=" + support.encode(redirectUri)
                + "&response_type=code&scope=" + support.encode("openid email profile")
                + "&state=" + support.encode(state)
                + "&nonce=" + support.encode(nonce)
                + "&prompt=select_account";
        return Response.ok(Map.of("success", true, "redirect_url", authUrl,
                        "message", "Redirigiendo a Google OAuth2"))
                .header("Set-Cookie", support.stateCookie(state, 600))
                .header("Set-Cookie", support.oauthNonceCookie(nonce, 600))
                .header("Set-Cookie", support.oauthFrontendCookie(frontend, 600))
                .build();
    }

    @GET
    @Path("/callback")
    @Produces(MediaType.TEXT_HTML)
    @Blocking
    public Response handleGoogleCallback(@QueryParam("code") String code,
                                         @QueryParam("state") String state,
                                         @QueryParam("error") String providerError,
                                         @Context HttpHeaders headers) {
        jakarta.ws.rs.core.Cookie stateCookie = headers.getCookies().get("oauth_state");
        String cookieValue = stateCookie == null ? null : stateCookie.getValue();
        jakarta.ws.rs.core.Cookie nonceCookie = headers.getCookies().get("oauth_nonce");
        String nonce = nonceCookie == null ? null : nonceCookie.getValue();
        String frontend = frontendFromCookie(headers);
        if (state == null || cookieValue == null
                || !MessageDigest.isEqual(state.getBytes(StandardCharsets.UTF_8),
                        cookieValue.getBytes(StandardCharsets.UTF_8))
                || nonce == null || nonce.isBlank() || !isAllowedFrontend(frontend)) {
            return clearOAuthCookies(Response.status(400).entity("Invalid OAuth state")
                    .type(MediaType.TEXT_PLAIN)).build();
        }
        if (providerError != null) {
            return redirectWithError(frontend, providerError);
        }
        if (code == null || code.isBlank()) {
            return clearOAuthCookies(Response.status(400).entity("Authorization code is required")
                    .type(MediaType.TEXT_PLAIN)).build();
        }
        try {
            GoogleOAuthConfigurationService.RuntimeSettings settings =
                    googleConfiguration.getRuntimeSettings();
            if (!settings.enabled()) {
                return redirectWithError(frontend, "Google OAuth no está configurado");
            }
            Map<String, Object> googleClaims = googleClient.exchangeCode(
                    code, frontend + CALLBACK_PATH, nonce, settings.clientId(), settings.clientSecret());
            UserAccount user = auth.googleUser(googleClaims);
            String token = auth.createSession(user);
            return clearOAuthCookies(Response.seeOther(URI.create(frontend + "/"))
                    .header("Set-Cookie", support.authCookie(token, AuthControllerSupport.TOKEN_TTL_SECONDS)))
                    .build();
        } catch (AuthService.AuthException e) {
            return redirectWithError(frontend, e.getMessage());
        } catch (Exception e) {
            LOG.error("Google web authentication failed", e);
            return redirectWithError(frontend, "Error al autenticar con Google");
        }
    }

    private Response redirectWithError(String frontend, String message) {
        return clearOAuthCookies(
                Response.seeOther(URI.create(frontend + "/login?error=" + support.encode(message))))
                .build();
    }

    private Response.ResponseBuilder clearOAuthCookies(Response.ResponseBuilder response) {
        return response
                .header("Set-Cookie", support.stateCookie("", 0))
                .header("Set-Cookie", support.oauthNonceCookie("", 0))
                .header("Set-Cookie", support.oauthFrontendCookie("", 0));
    }

    private String newRandomToken() {
        byte[] value = new byte[32];
        RANDOM.nextBytes(value);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value);
    }

    private String frontendFromCookie(HttpHeaders headers) {
        jakarta.ws.rs.core.Cookie cookie = headers.getCookies().get("oauth_frontend");
        if (cookie == null) return null;
        try {
            return new String(Base64.getUrlDecoder().decode(cookie.getValue()), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private boolean isAllowedFrontend(String frontend) {
        if (frontend == null || frontend.isBlank()) {
            return false;
        }
        try {
            URI uri = URI.create(frontend);
            if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                    || uri.getHost() == null || uri.getUserInfo() != null) {
                return false;
            }
            String origin = uri.getScheme() + "://" + uri.getAuthority();
            return java.util.Arrays.stream(frontendOrigins.split(","))
                    .map(String::trim)
                    .filter(value -> !value.isEmpty())
                    .anyMatch(value -> origin.equals(normalizeFrontend(value)));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private String normalizeFrontend(String frontend) {
        URI uri = URI.create(frontend);
        return uri.getScheme() + "://" + uri.getAuthority();
    }
}
