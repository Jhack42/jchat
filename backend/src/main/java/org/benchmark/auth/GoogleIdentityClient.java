package org.benchmark.auth;

import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;

@ApplicationScoped
public class GoogleIdentityClient {
    private static final String TOKEN_INFO_URL = "https://oauth2.googleapis.com/tokeninfo?id_token=";
    private static final String TOKEN_URL = "https://oauth2.googleapis.com/token";

    @Inject
    ObjectMapper objectMapper;

    @ConfigProperty(name = "auth.google.client-id")
    String clientId;

    @ConfigProperty(name = "auth.google.client-secret")
    String clientSecret;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    public Map<String, Object> verifyIdToken(String idToken) {
        return verifyIdToken(idToken, null, clientId);
    }

    public Map<String, Object> verifyIdToken(String idToken, String expectedClientId) {
        return verifyIdToken(idToken, null, expectedClientId);
    }

    private Map<String, Object> verifyIdToken(
            String idToken, String expectedNonce, String expectedClientId) {
        if (idToken == null || idToken.isBlank()) {
            throw new AuthService.AuthException(400, "ID Token requerido");
        }
        requireClientId(expectedClientId);
        try {
            String url = TOKEN_INFO_URL + URLEncoder.encode(idToken, StandardCharsets.UTF_8);
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(10))
                    .GET()
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new AuthService.AuthException(401, "Token inválido o expirado");
            }
            Map<String, Object> claims = objectMapper.readValue(response.body(), new TypeReference<Map<String, Object>>() {});
            validateGoogleClaims(claims, expectedClientId);
            if (expectedNonce != null && !expectedNonce.equals(claims.get("nonce"))) {
                throw new AuthService.AuthException(401, "Nonce de Google inválido");
            }
            return claims;
        } catch (AuthService.AuthException e) {
            throw e;
        } catch (Exception e) {
            throw new AuthService.AuthException(502, "No se pudo validar el token con Google");
        }
    }

    public Map<String, Object> exchangeCode(String code, String redirectUri, String expectedNonce) {
        return exchangeCode(code, redirectUri, expectedNonce, clientId, clientSecret);
    }

    public Map<String, Object> exchangeCode(
            String code,
            String redirectUri,
            String expectedNonce,
            String expectedClientId,
            String expectedClientSecret) {
        requireClientId(expectedClientId);
        if (expectedClientSecret == null || expectedClientSecret.isBlank()
                || "not-configured".equals(expectedClientSecret)) {
            throw new AuthService.AuthException(503, "Google OAuth web authentication is not configured");
        }
        if (redirectUri == null || redirectUri.isBlank() || expectedNonce == null || expectedNonce.isBlank()) {
            throw new AuthService.AuthException(400, "Google OAuth redirect URI and nonce are required");
        }
        try {
            String form = "code=" + encode(code)
                    + "&client_id=" + encode(expectedClientId)
                    + "&client_secret=" + encode(expectedClientSecret)
                    + "&redirect_uri=" + encode(redirectUri)
                    + "&grant_type=authorization_code";
            HttpRequest request = HttpRequest.newBuilder(URI.create(TOKEN_URL))
                    .timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(form))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new AuthService.AuthException(
                        401, googleExchangeError(response.statusCode(), response.body()));
            }
            Map<String, Object> tokenResponse = objectMapper.readValue(response.body(), new TypeReference<Map<String, Object>>() {});
            Object idToken = tokenResponse.get("id_token");
            if (!(idToken instanceof String value)) {
                throw new AuthService.AuthException(401, "Google no devolvió un ID Token");
            }
            return verifyIdToken(value, expectedNonce, expectedClientId);
        } catch (AuthService.AuthException e) {
            throw e;
        } catch (Exception e) {
            throw new AuthService.AuthException(502, "No se pudo completar el inicio de sesión con Google");
        }
    }

    private void validateGoogleClaims(Map<String, Object> claims, String expectedClientId) {
        if (!expectedClientId.equals(claims.get("aud"))) {
            throw new AuthService.AuthException(401, "Token no válido para esta aplicación");
        }
        Object expiry = claims.get("exp");
        long expirySeconds;
        try {
            expirySeconds = Long.parseLong(String.valueOf(expiry));
        } catch (NumberFormatException e) {
            throw new AuthService.AuthException(401, "Token de Google inválido");
        }
        if (expirySeconds <= Instant.now().getEpochSecond()) {
            throw new AuthService.AuthException(401, "Token expirado");
        }
        if (!"true".equalsIgnoreCase(String.valueOf(claims.get("email_verified")))) {
            throw new AuthService.AuthException(403, "Google no verificó el correo electrónico");
        }
        Object issuer = claims.get("iss");
        if (issuer != null && !("accounts.google.com".equals(issuer) || "https://accounts.google.com".equals(issuer))) {
            throw new AuthService.AuthException(401, "Emisor de token inválido");
        }
    }

    private void requireClientId(String expectedClientId) {
        if (expectedClientId == null || expectedClientId.isBlank()
                || "not-configured".equals(expectedClientId)) {
            throw new AuthService.AuthException(503, "Google authentication is not configured");
        }
    }

    String googleExchangeError(int statusCode, String responseBody) {
        Map<String, Object> errorResponse;
        try {
            errorResponse = objectMapper.readValue(
                    responseBody, new TypeReference<Map<String, Object>>() {});
        } catch (JacksonException e) {
            return "Google rechazó el código de autorización (HTTP " + statusCode
                    + "). Revisa las credenciales y la URI de redirección de OAuth.";
        }

        Object rawCode = errorResponse.get("error");
        String errorCode = rawCode instanceof String value
                && value.matches("[A-Za-z0-9._-]{1,60}")
                ? value
                : "HTTP " + statusCode;
        Object rawDescription = errorResponse.get("error_description");
        String description = rawDescription instanceof String value
                ? value.replaceAll("[\\p{Cntrl}]+", " ").trim()
                : "";
        if (description.length() > 200) {
            description = description.substring(0, 200);
        }

        return "Google rechazó el código de autorización (" + errorCode + ")"
                + (description.isBlank() ? "." : ": " + description)
                + " Revisa el Client ID, Client Secret y la URI de redirección configurada.";
    }

    private String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
