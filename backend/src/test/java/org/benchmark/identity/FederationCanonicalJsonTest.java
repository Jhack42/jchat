package org.benchmark.identity;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class FederationCanonicalJsonTest {
    @Test
    void sortsObjectPropertiesAndPreservesArrayOrder() {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("z", List.of("second", "first"));
        input.put("a", 1);

        byte[] result = new FederationCanonicalJson(new ObjectMapper()).encode(input);

        assertEquals(
                "{\"a\":1,\"z\":[\"second\",\"first\"]}",
                new String(result, StandardCharsets.UTF_8));
    }

    @Test
    void rejectsNonIntegerNumbersInSignedDocuments() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new FederationCanonicalJson(new ObjectMapper()).encode(Map.of("value", 1.5)));
    }

    @Test
    void rejectsDuplicatePropertiesWhenParsingProposalJson() {
        FederationAllianceService service = new FederationAllianceService();

        assertThrows(
                FederationAllianceService.FederationException.class,
                () -> service.receiveProposalJson(
                        "{\"document\":{\"schema\":\"first\",\"schema\":\"second\"},"
                                + "\"signature\":{\"algorithm\":\"Ed25519\","
                                + "\"keyId\":\"key\",\"value\":\"signature\"}}"));
    }
}
