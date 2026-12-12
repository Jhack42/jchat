package org.benchmark.auth;

import org.junit.jupiter.api.Test;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EmailServiceTest {
    @Test
    void smtpDeliveryTimeoutIsLongerThanPhaseTimeoutAndCapped() {
        assertEquals(30L, EmailService.deliveryTimeoutSeconds(5));
        assertEquals(120L, EmailService.deliveryTimeoutSeconds(120));
    }

    @Test
    void identifiesTimeoutsWrappedByAsyncMailClient() {
        assertTrue(EmailService.isTimeoutFailure(
                new ExecutionException(new TimeoutException())));
        assertFalse(EmailService.isTimeoutFailure(
                new ExecutionException(new IllegalStateException("SMTP authentication failed"))));
    }

    @Test
    void smtpDiagnosticsRedactCredentialsAndEmailAddresses() {
        EmailService service = new EmailService();
        SmtpConfigurationService.RuntimeSettings settings =
                new SmtpConfigurationService.RuntimeSettings(
                        "sender@example.com",
                        "smtp.example.com",
                        587,
                        "smtp-user@example.com",
                        "smtp-secret",
                        "REQUIRED",
                        5,
                        false,
                        "REQUIRED",
                        false,
                        "PLAIN LOGIN");

        String diagnostic = service.diagnosticSummary(
                new IllegalStateException(
                        "Login failed for smtp-user@example.com using smtp-secret; recipient admin@example.com"),
                settings,
                "admin@example.com");

        assertTrue(diagnostic.contains("[redactado]"));
        assertFalse(diagnostic.contains("smtp-user@example.com"));
        assertFalse(diagnostic.contains("smtp-secret"));
        assertFalse(diagnostic.contains("admin@example.com"));
        assertFalse(diagnostic.contains("sender@example.com"));
    }

    @Test
    void timeoutDiagnosticIncludesSafeConnectionContextAndPossibleStages() {
        EmailService service = new EmailService();
        SmtpConfigurationService.RuntimeSettings settings =
                new SmtpConfigurationService.RuntimeSettings(
                        "sender@example.com",
                        "smtp.example.com",
                        587,
                        "smtp-user@example.com",
                        "smtp-secret",
                        "REQUIRED",
                        5,
                        false,
                        "REQUIRED",
                        false,
                        "PLAIN LOGIN");

        String diagnostic = service.timeoutDiagnosticSummary(
                new TimeoutException(),
                settings,
                "admin@example.com",
                EmailService.deliveryTimeoutSeconds(settings.timeoutSeconds()));

        assertTrue(diagnostic.contains("Límite total de envío: 30 segundos"));
        assertTrue(diagnostic.contains("Servidor: smtp.example.com:587"));
        assertTrue(diagnostic.contains("negociación TLS"));
        assertTrue(diagnostic.contains("no informó cuál"));
        assertFalse(diagnostic.contains("smtp-user@example.com"));
        assertFalse(diagnostic.contains("smtp-secret"));
        assertFalse(diagnostic.contains("admin@example.com"));
        assertFalse(diagnostic.contains("sender@example.com"));
    }
}
