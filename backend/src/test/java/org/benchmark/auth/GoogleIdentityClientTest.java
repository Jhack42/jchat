package org.benchmark.auth;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertTrue;

class GoogleIdentityClientTest {
    @Test
    void includesGoogleOAuthErrorCodeAndDescription() {
        GoogleIdentityClient client = new GoogleIdentityClient();
        client.objectMapper = new ObjectMapper();

        String message = client.googleExchangeError(
                400,
                "{\"error\":\"invalid_grant\",\"error_description\":\"Bad Request\"}");

        assertTrue(message.contains("(invalid_grant): Bad Request"));
        assertTrue(message.contains("URI de redirección"));
    }

    @Test
    void givesActionableMessageForInvalidGoogleErrorBody() {
        GoogleIdentityClient client = new GoogleIdentityClient();
        client.objectMapper = new ObjectMapper();

        String message = client.googleExchangeError(502, "not-json");

        assertTrue(message.contains("HTTP 502"));
        assertTrue(message.contains("URI de redirección"));
    }
}
