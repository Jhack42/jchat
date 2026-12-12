package org.benchmark.auth;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SmtpConfigurationServiceTest {
    @Test
    void removesNonLettersFromSmtpPassword() {
        assertEquals(
                "jbsksvcnmcfjrfle",
                SmtpConfigurationService.normalizeSmtpPassword("## **jbsk svcn mcfj rfle **"));
    }
}
