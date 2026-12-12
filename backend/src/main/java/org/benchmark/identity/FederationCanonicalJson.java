package org.benchmark.identity;

import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

final class FederationCanonicalJson {
    private final ObjectMapper objectMapper;

    FederationCanonicalJson(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    byte[] encode(Object value) {
        return canonicalize(value).getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    private String canonicalize(Object value) {
        if (value == null) return "null";
        if (value instanceof String text) {
            return objectMapper.writeValueAsString(text);
        }
        if (value instanceof Boolean bool) return bool.toString();
        if (value instanceof Number number) {
            String representation = number.toString();
            if (!representation.matches("-?(0|[1-9][0-9]*)")) {
                throw new IllegalArgumentException("La alianza contiene un número no entero.");
            }
            return representation;
        }
        if (value instanceof Map<?, ?> map) {
            TreeMap<String, Object> sorted = new TreeMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (!(entry.getKey() instanceof String key)
                        || sorted.putIfAbsent(key, entry.getValue()) != null) {
                    throw new IllegalArgumentException("La alianza contiene claves JSON inválidas.");
                }
            }
            List<String> fields = new ArrayList<>(sorted.size());
            sorted.forEach((key, child) -> fields.add(
                    objectMapper.writeValueAsString(key) + ":" + canonicalize(child)));
            return "{" + String.join(",", fields) + "}";
        }
        if (value instanceof List<?> list) {
            List<String> values = list.stream().map(this::canonicalize).toList();
            return "[" + String.join(",", values) + "]";
        }
        throw new IllegalArgumentException("La alianza contiene un tipo JSON no admitido.");
    }
}
