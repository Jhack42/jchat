package org.benchmark.identity;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@ApplicationScoped
public class FederationRemoteServerClient {
    private static final String DESCRIPTOR_DOMAIN = "JCHAT_SERVER_DESCRIPTOR_V1\n";
    private static final int MAX_RESPONSE_BYTES = 64 * 1024;
    private static final ObjectMapper STRICT_JSON_MAPPER = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .build();
    private static final Set<String> DESCRIPTOR_FIELDS =
            Set.of("schema", "serverId", "origin", "keyId", "publicKey", "profile");
    private static final Set<String> PROFILE_FIELDS =
            Set.of("title", "description", "imageUrl", "userCount");
    private static final HttpClient HTTP_CLIENT = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    @Inject
    ObjectMapper objectMapper;

    public record RemoteServer(
            URI origin,
            String serverId,
            String keyId,
            byte[] publicKey,
            Map<String, Object> descriptor,
            FederationServerProfileService.DescriptorSignature signature) {
    }

    public record AcceptanceAcknowledgement(String serverId, String keyId, String signature) {
    }

    public static final class RemoteServerException extends RuntimeException {
        private final int status;

        public RemoteServerException(int status, String message) {
            super(message);
            this.status = status;
        }

        public int status() {
            return status;
        }
    }

    public RemoteServer discover(String input) {
        List<URI> candidates = originCandidates(input);
        RemoteServerException lastConnectionError = null;
        for (URI origin : candidates) {
            try {
                return fetchDescriptor(origin);
            } catch (RemoteServerException exception) {
                if (candidates.size() == 1 || exception.status() != 502 && exception.status() != 504) {
                    throw exception;
                }
                lastConnectionError = exception;
            }
        }
        throw lastConnectionError == null
                ? new RemoteServerException(400, "Indica un dominio o una dirección HTTP(S) válida.")
                : lastConnectionError;
    }

    public static URI canonicalOrigin(String input) {
        return parseOrigin(input);
    }

    public RemoteServer verifyDescriptor(FederationServerProfileService.PublicDescriptor envelope) {
        if (envelope == null || envelope.descriptor() == null || envelope.signature() == null) {
            throw new RemoteServerException(400, "El descriptor del servidor está incompleto.");
        }
        Map<String, Object> descriptor = envelope.descriptor();
        if (!descriptor.keySet().equals(DESCRIPTOR_FIELDS)
                || !"jchat.server-descriptor-v1".equals(descriptor.get("schema"))) {
            throw new RemoteServerException(400, "El descriptor no es compatible con JChat.");
        }
        String serverId = stringValue(descriptor.get("serverId"));
        String keyId = stringValue(descriptor.get("keyId"));
        String publicKeyValue = stringValue(descriptor.get("publicKey"));
        String originValue = stringValue(descriptor.get("origin"));
        Object profileValue = descriptor.get("profile");
        if (serverId == null || keyId == null || keyId.isBlank()
                || keyId.length() > 128
                || publicKeyValue == null || originValue == null
                || !(profileValue instanceof Map<?, ?> profile)) {
            throw new RemoteServerException(400, "La identidad del servidor no es válida.");
        }
        URI origin = parseOrigin(originValue);
        try {
            if (!UUID.fromString(serverId).toString().equals(serverId)) {
                throw new RemoteServerException(400, "El identificador del servidor no es válido.");
            }
            validateProfile(profile);
            byte[] publicKey = IdentityCrypto.decodeKey(publicKeyValue);
            FederationServerProfileService.DescriptorSignature signature = envelope.signature();
            if (!"Ed25519".equals(signature.algorithm())
                    || !keyId.equals(signature.keyId())
                    || !IdentityCrypto.verify(
                            publicKey,
                            concat(DESCRIPTOR_DOMAIN.getBytes(StandardCharsets.UTF_8),
                                    new FederationCanonicalJson(objectMapper).encode(descriptor)),
                            IdentityCrypto.decodeSignature(signature.value()))) {
                throw new RemoteServerException(400, "La firma del descriptor de JChat no es válida.");
            }
            return new RemoteServer(
                    origin,
                    serverId,
                    keyId,
                    publicKey,
                    Map.copyOf(descriptor),
                    signature);
        } catch (IllegalArgumentException exception) {
            throw new RemoteServerException(400, "La identidad o firma del servidor no es válida.");
        } catch (Exception exception) {
            throw new RemoteServerException(400, "No se pudo verificar el descriptor de JChat.");
        }
    }

    public AcceptanceAcknowledgement sendProposal(RemoteServer remote, String rawProposal) {
        URI endpoint = remote.origin().resolve("/api/federation/v1/alliances/proposals");
        Map<?, ?> result = sendSignedRequest(endpoint, rawProposal);
        Object proposal = result.get("proposal");
        if (!(proposal instanceof Map<?, ?> accepted)
                || !"ACTIVE".equals(accepted.get("status"))) {
            return null;
        }
        String serverId = stringValue(accepted.get("acceptedByServerId"));
        String keyId = stringValue(accepted.get("acceptanceKeyId"));
        String signature = stringValue(accepted.get("acceptanceSignature"));
        if (serverId == null || keyId == null || signature == null) {
            throw new RemoteServerException(502, "La confirmación firmada del servidor remoto está incompleta.");
        }
        return new AcceptanceAcknowledgement(serverId, keyId, signature);
    }

    public void sendAcceptance(String origin, String allianceId, String rawAcceptance) {
        URI endpoint = canonicalOrigin(origin)
                .resolve("/api/federation/v1/alliances/" + allianceId + "/acceptance");
        sendSignedRequest(endpoint, rawAcceptance);
    }

    private Map<?, ?> sendSignedRequest(URI endpoint, String rawPayload) {
        ensureSafeAddress(endpoint);
        HttpRequest request = HttpRequest.newBuilder(endpoint)
                .timeout(Duration.ofSeconds(10))
                .header("Accept", "application/json")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(rawPayload))
                .build();
        HttpResponse<InputStream> response = send(request);
        try (InputStream body = response.body()) {
            String contentType = response.headers().firstValue("Content-Type").orElse("");
            if (!contentType.toLowerCase(java.util.Locale.ROOT).startsWith("application/json")) {
                throw new RemoteServerException(502, "El servidor remoto no devolvió una respuesta JSON válida.");
            }
            byte[] bytes = readBounded(body);
            if (response.statusCode() != 202 && response.statusCode() != 200) {
                String message = errorMessage(bytes);
                throw new RemoteServerException(
                        response.statusCode() >= 400 && response.statusCode() < 500 ? 409 : 502,
                        message == null ? "El servidor remoto rechazó la solicitud de alianza." : message);
            }
            Map<?, ?> result = readObject(bytes);
            if (!Boolean.TRUE.equals(result.get("success"))) {
                throw new RemoteServerException(502, "El servidor remoto no confirmó la solicitud de alianza.");
            }
            return result;
        } catch (IOException exception) {
            throw new RemoteServerException(502, "No se pudo leer la respuesta del servidor remoto.");
        }
    }

    public String serialize(Object value) {
        return objectMapper.writeValueAsString(value);
    }

    private RemoteServer fetchDescriptor(URI origin) {
        URI endpoint = origin.resolve("/api/federation/v1/descriptor");
        ensureSafeAddress(endpoint);
        HttpRequest request = HttpRequest.newBuilder(endpoint)
                .timeout(Duration.ofSeconds(10))
                .header("Accept", "application/json")
                .GET()
                .build();
        HttpResponse<InputStream> response = send(request);
        try (InputStream body = response.body()) {
            if (response.statusCode() != 200) {
                String remoteMessage = errorMessage(readBounded(body));
                throw new RemoteServerException(
                        response.statusCode() >= 500 ? 502 : 400,
                        remoteMessage == null || remoteMessage.isBlank()
                                ? "La dirección no respondió como un servidor JChat con federación habilitada."
                                : remoteMessage);
            }
            String contentType = response.headers().firstValue("Content-Type").orElse("");
            if (!contentType.toLowerCase(java.util.Locale.ROOT).startsWith("application/json")) {
                throw new RemoteServerException(400, "La dirección no devolvió un descriptor JSON de JChat.");
            }
            Map<?, ?> envelope = readObject(readBounded(body));
            Object descriptor = envelope.get("descriptor");
            Object signature = envelope.get("signature");
            if (!(descriptor instanceof Map<?, ?> rawDescriptor)
                    || !(signature instanceof Map<?, ?> rawSignature)) {
                throw new RemoteServerException(400, "La dirección no devolvió un descriptor de JChat válido.");
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> typedDescriptor = (Map<String, Object>) rawDescriptor;
            FederationServerProfileService.DescriptorSignature typedSignature =
                    new FederationServerProfileService.DescriptorSignature(
                            stringValue(rawSignature.get("algorithm")),
                            stringValue(rawSignature.get("keyId")),
                            stringValue(rawSignature.get("value")));
            RemoteServer remote = verifyDescriptor(
                    new FederationServerProfileService.PublicDescriptor(typedDescriptor, typedSignature));
            if (!origin.equals(remote.origin())) {
                throw new RemoteServerException(
                        409,
                        "El origen declarado no coincide con la dirección consultada.");
            }
            return remote;
        } catch (IOException exception) {
            throw new RemoteServerException(502, "No se pudo leer el descriptor del servidor remoto.");
        }
    }

    private HttpResponse<InputStream> send(HttpRequest request) {
        try {
            return HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofInputStream());
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new RemoteServerException(502, "Se interrumpió la conexión con el servidor remoto.");
        } catch (IOException exception) {
            if (exception instanceof java.net.http.HttpTimeoutException) {
                throw new RemoteServerException(504, "El servidor remoto tardó demasiado en responder.");
            }
            throw new RemoteServerException(502, "No se pudo conectar con el servidor remoto.");
        }
    }

    static List<URI> originCandidates(String input) {
        if (input == null || input.isBlank()) {
            throw new RemoteServerException(400, "Escribe el dominio o la dirección IP del servidor.");
        }
        String value = input.strip();
        boolean hasScheme = value.matches("(?i)^https?://.*");
        if (value.contains("://") && !hasScheme) {
            throw new RemoteServerException(400, "Solo se permiten direcciones HTTP o HTTPS.");
        }
        if (hasScheme) return List.of(parseOrigin(value));
        URI https;
        URI http;
        try {
            https = parseOrigin("https://" + value);
            http = parseOrigin("http://" + value);
        } catch (RemoteServerException exception) {
            throw new RemoteServerException(400, "Escribe un dominio o una dirección IP válida.");
        }
        return List.of(https, http);
    }

    private static URI parseOrigin(String value) {
        if (value == null || value.isBlank()) {
            throw new RemoteServerException(400, "La dirección del servidor no es válida.");
        }
        try {
            URI input = URI.create(value);
            String scheme = input.getScheme() == null
                    ? null
                    : input.getScheme().toLowerCase(java.util.Locale.ROOT);
            if (!"http".equals(scheme) && !"https".equals(scheme)
                    || input.getHost() == null
                    || input.getUserInfo() != null
                    || input.getQuery() != null
                    || input.getFragment() != null
                    || input.getPath() != null && !input.getPath().isEmpty() && !"/".equals(input.getPath())
                    || input.getPort() < -1 || input.getPort() == 0 || input.getPort() > 65535) {
                throw new RemoteServerException(400, "Usa solo el dominio o IP del servidor, sin ruta adicional.");
            }
            String host = input.getHost().toLowerCase(java.util.Locale.ROOT);
            int port = input.getPort();
            if ("http".equals(scheme) && port == 80 || "https".equals(scheme) && port == 443) {
                port = -1;
            }
            return new URI(scheme, null, host, port, "", null, null);
        } catch (URISyntaxException | IllegalArgumentException exception) {
            throw new RemoteServerException(400, "La dirección del servidor no es válida.");
        }
    }

    private static void ensureSafeAddress(URI uri) {
        String host = uri.getHost();
        if (host.startsWith("[") && host.endsWith("]")) {
            host = host.substring(1, host.length() - 1);
        }
        try {
            for (InetAddress address : InetAddress.getAllByName(host)) {
                if (isBlockedAddress(address)) {
                    throw new RemoteServerException(
                            400,
                            "La dirección apunta a una IP local protegida o reservada.");
                }
            }
        } catch (UnknownHostException exception) {
            throw new RemoteServerException(400, "No se pudo resolver el dominio del servidor.");
        }
    }

    static boolean isBlockedAddress(InetAddress address) {
        if (address.isAnyLocalAddress()
                || address.isLoopbackAddress()
                || address.isLinkLocalAddress()
                || address.isMulticastAddress()) {
            return true;
        }
        byte[] bytes = address.getAddress();
        if (!(address instanceof Inet4Address)) return false;
        int first = bytes[0] & 0xff;
        int second = bytes[1] & 0xff;
        int third = bytes[2] & 0xff;
        return first == 0
                || first >= 224
                || first == 100 && second >= 64 && second <= 127
                || first == 192 && second == 0 && third == 0
                || first == 192 && second == 0 && third == 2
                || first == 198 && (second == 18 || second == 19)
                || first == 198 && second == 51 && third == 100
                || first == 203 && second == 0 && third == 113
                || first == 255;
    }

    private static void validateProfile(Map<?, ?> profile) {
        if (!PROFILE_FIELDS.containsAll(profile.keySet())) {
            throw new RemoteServerException(400, "El perfil público del servidor contiene campos no admitidos.");
        }
        for (String field : List.of("title", "description", "imageUrl")) {
            Object value = profile.get(field);
            if (value != null && !(value instanceof String)) {
                throw new RemoteServerException(400, "El perfil público del servidor no es válido.");
            }
            if (value instanceof String text) {
                int maxLength = switch (field) {
                    case "title" -> 120;
                    case "description" -> 1000;
                    default -> 1000;
                };
                if (text.length() > maxLength) {
                    throw new RemoteServerException(400, "El perfil público del servidor excede sus límites.");
                }
                if ("imageUrl".equals(field)) {
                    try {
                        URI image = URI.create(text);
                        if (!("http".equalsIgnoreCase(image.getScheme())
                                || "https".equalsIgnoreCase(image.getScheme()))
                                || image.getHost() == null
                                || image.getUserInfo() != null) {
                            throw new RemoteServerException(400, "La imagen del perfil remoto no es válida.");
                        }
                    } catch (IllegalArgumentException exception) {
                        throw new RemoteServerException(400, "La imagen del perfil remoto no es válida.");
                    }
                }
            }
        }
        Object count = profile.get("userCount");
        if (count != null) {
            if (!(count instanceof Number number) || !number.toString().matches("0|[1-9][0-9]*")) {
                throw new RemoteServerException(400, "La cantidad de usuarios publicada no es válida.");
            }
            try {
                Long.parseLong(number.toString());
            } catch (NumberFormatException exception) {
                throw new RemoteServerException(400, "La cantidad de usuarios publicada no es válida.");
            }
        }
    }

    private static byte[] readBounded(InputStream input) throws IOException {
        byte[] bytes = input.readNBytes(MAX_RESPONSE_BYTES + 1);
        if (bytes.length > MAX_RESPONSE_BYTES) {
            throw new RemoteServerException(502, "La respuesta del servidor remoto es demasiado grande.");
        }
        return bytes;
    }

    private static Map<?, ?> readObject(byte[] bytes) {
        try {
            Object value = STRICT_JSON_MAPPER.readValue(bytes, Object.class);
            if (value instanceof Map<?, ?> map) return map;
            throw new RemoteServerException(400, "La respuesta del servidor no tiene el formato esperado.");
        } catch (JacksonException exception) {
            throw new RemoteServerException(400, "La respuesta del servidor no contiene JSON válido.");
        }
    }

    private static String errorMessage(byte[] bytes) {
        try {
            Object value = STRICT_JSON_MAPPER.readValue(bytes, Object.class);
            if (value instanceof Map<?, ?> map && map.get("message") instanceof String message) {
                return message;
            }
        } catch (JacksonException ignored) {
            return null;
        }
        return null;
    }

    private static String stringValue(Object value) {
        return value instanceof String text ? text : null;
    }

    private static byte[] concat(byte[] left, byte[] right) {
        byte[] result = java.util.Arrays.copyOf(left, left.length + right.length);
        System.arraycopy(right, 0, result, left.length, right.length);
        return result;
    }
}
