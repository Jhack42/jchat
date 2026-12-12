package org.benchmark.identity;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@ApplicationScoped
public class FederationAllianceService {
    private static final String ALLIANCE_DOMAIN = "JCHAT_FEDERATION_ALLIANCE_V1\n";
    private static final String EVENT_DOMAIN = "JCHAT_FEDERATION_EVENT_V1\n";
    private static final ObjectMapper STRICT_JSON_MAPPER = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .build();
    private static final Set<String> DOCUMENT_FIELDS = Set.of(
            "schema", "version", "allianceId", "sequence", "servers",
            "issuedAt", "expiresAt", "capabilities", "policy");

    @Inject
    EntityManager entityManager;

    @Inject
    ObjectMapper objectMapper;

    @Inject
    FederationServerSigningService serverSigning;

    @Inject
    FederationRemoteServerClient remoteServerClient;

    public record AllianceView(
            String allianceId,
            String serverId,
            String domain,
            String displayName,
            String status,
            String direction,
            String createdAt,
            String expiresAt,
            boolean localSignaturePresent,
            boolean remoteSignaturePresent,
            boolean canAccept,
            boolean canRevoke) {
    }

    public record ProposalSignature(String algorithm, String keyId, String value) {
    }

    public record Proposal(
            Map<String, Object> document,
            ProposalSignature signature,
            FederationServerProfileService.PublicDescriptor senderDescriptor) {
    }

    public record ProposalResult(
            String allianceId,
            String status,
            String acceptedByServerId,
            String acceptanceKeyId,
            String acceptanceSignature) {
    }

    public record OutgoingProposal(String allianceId, Map<String, Object> document, ProposalSignature signature) {
    }

    public record AllianceChange(String allianceId, String status) {
    }

    public record AcceptanceDelivery(String origin, String serverId, String keyId, String signature) {
    }

    public record AcceptanceResult(String allianceId, String status) {
    }

    public ProposalResult receiveProposalJson(String rawProposal) {
        try {
            return receiveProposal(STRICT_JSON_MAPPER.readValue(rawProposal, Proposal.class));
        } catch (JacksonException exception) {
            throw new FederationException(400, "El JSON de la propuesta no es válido.");
        }
    }

    @Transactional
    public List<AllianceView> listAlliances() {
        @SuppressWarnings("unchecked")
        List<Object[]> rows = entityManager.createNativeQuery("""
                SELECT a.alianza_id, a.servidor_remoto_id, s.dominio_canonico,
                       s.nombre_visible, a.estado, a.fecha_creacion, a.fecha_expiracion,
                       a.firma_local IS NOT NULL, a.firma_remota IS NOT NULL
                FROM public.federacion_alianzas_v1 a
                JOIN public.federacion_servidores s
                  ON s.servidor_id = a.servidor_remoto_id
                WHERE a.servidor_local_id = (
                    SELECT local.servidor_id
                    FROM public.servidor_instancia local
                    WHERE local.instancia_unica = TRUE
                )
                ORDER BY CASE a.estado
                    WHEN 'PENDING' THEN 0
                    WHEN 'ACTIVE' THEN 1
                    WHEN 'SUSPENDED' THEN 2
                    ELSE 3
                END, a.fecha_creacion DESC
                """).getResultList();

        List<AllianceView> alliances = new ArrayList<>(rows.size());
        for (Object[] row : rows) {
            boolean localSignature = Boolean.TRUE.equals(row[7]);
            boolean remoteSignature = Boolean.TRUE.equals(row[8]);
            String status = stringValue(row[4]);
            boolean pending = "PENDING".equals(status);
            alliances.add(new AllianceView(
                    stringValue(row[0]),
                    stringValue(row[1]),
                    stringValue(row[2]),
                    stringValue(row[3]),
                    status,
                    pending ? (remoteSignature && !localSignature ? "INCOMING" : "OUTGOING") : null,
                    stringValue(row[5]),
                    stringValue(row[6]),
                    localSignature,
                    remoteSignature,
                    pending && remoteSignature && !localSignature,
                    !Set.of("REVOKED", "EXPIRED").contains(status)));
        }
        return List.copyOf(alliances);
    }

    @Transactional
    public ProposalResult receiveProposal(Proposal proposal) {
        ValidatedProposal validated = validateProposal(proposal);
        registerRemoteServer(validated.remoteServer());
        @SuppressWarnings("unchecked")
        List<Object[]> existing = entityManager.createNativeQuery("""
                SELECT alianza_id, huella_documento, firma_remota, estado,
                       firma_local, identificador_clave_local, servidor_local_id
                FROM public.federacion_alianzas_v1
                WHERE servidor_local_id = :localId AND servidor_remoto_id = :remoteId
                  AND estado IN ('PENDING', 'ACTIVE', 'SUSPENDED')
                """)
                .setParameter("localId", validated.localServerId())
                .setParameter("remoteId", validated.remoteServerId())
                .getResultList();
        if (!existing.isEmpty()) {
            Object[] row = existing.get(0);
            if (validated.allianceId().toString().equals(stringValue(row[0]))
                    && row[1] instanceof byte[] existingHash
                    && java.security.MessageDigest.isEqual(validated.documentHash(), existingHash)
                    && row[2] instanceof byte[] existingSignature
                    && java.security.MessageDigest.isEqual(validated.signature(), existingSignature)) {
                if ("ACTIVE".equals(stringValue(row[3])) && row[4] instanceof byte[] acceptance) {
                    return new ProposalResult(
                            validated.allianceId().toString(),
                            "ACTIVE",
                            stringValue(row[6]),
                            stringValue(row[5]),
                            IdentityCrypto.encode(acceptance));
                }
                return new ProposalResult(validated.allianceId().toString(), "PENDING", null, null, null);
            }
            throw new FederationException(409, "Ya existe una solicitud o alianza vigente con ese servidor.");
        }

        entityManager.createNativeQuery("""
                INSERT INTO public.federacion_alianzas_v1 (
                    alianza_id, servidor_local_id, servidor_remoto_id, secuencia,
                    documento_canonico, huella_documento, identificador_clave_remota,
                    firma_remota, capacidades, politica_federacion, estado,
                    fecha_inicio, fecha_expiracion)
                VALUES (
                    :allianceId, :localId, :remoteId, :sequence,
                    :document, :hash, :remoteKeyId, :signature,
                    CAST(:capabilities AS jsonb), CAST(:policy AS jsonb),
                    'PENDING', :issuedAt, :expiresAt)
                """)
                .setParameter("allianceId", validated.allianceId())
                .setParameter("localId", validated.localServerId())
                .setParameter("remoteId", validated.remoteServerId())
                .setParameter("sequence", validated.sequence())
                .setParameter("document", validated.canonicalDocument())
                .setParameter("hash", validated.documentHash())
                .setParameter("remoteKeyId", validated.remoteKeyId())
                .setParameter("signature", validated.signature())
                .setParameter("capabilities", objectMapper.writeValueAsString(validated.capabilities()))
                .setParameter("policy", objectMapper.writeValueAsString(validated.policy()))
                .setParameter("issuedAt", OffsetDateTime.ofInstant(validated.issuedAt(), ZoneOffset.UTC))
                .setParameter("expiresAt", OffsetDateTime.ofInstant(validated.expiresAt(), ZoneOffset.UTC))
                .executeUpdate();

        return new ProposalResult(validated.allianceId().toString(), "PENDING", null, null, null);
    }

    @Transactional
    public OutgoingProposal createOutgoingProposal(FederationRemoteServerClient.RemoteServer remote) {
        Object[] local = localServer();
        UUID localServerId = UUID.fromString(stringValue(local[0]));
        UUID remoteServerId = UUID.fromString(remote.serverId());
        if (localServerId.equals(remoteServerId)) {
            throw new FederationException(400, "No puedes crear una alianza con este mismo servidor.");
        }

        registerRemoteServer(remote);
        @SuppressWarnings("unchecked")
        List<Object[]> existing = entityManager.createNativeQuery("""
                SELECT alianza_id, estado, documento_canonico, firma_local,
                       identificador_clave_local
                FROM public.federacion_alianzas_v1
                WHERE servidor_local_id = :localId AND servidor_remoto_id = :remoteId
                  AND estado IN ('PENDING', 'ACTIVE', 'SUSPENDED')
                FOR UPDATE
                """)
                .setParameter("localId", localServerId)
                .setParameter("remoteId", remoteServerId)
                .getResultList();
        if (!existing.isEmpty()) {
            Object[] row = existing.get(0);
            if ("PENDING".equals(stringValue(row[1])) && row[3] instanceof byte[] localSignature) {
                Map<String, Object> document = parseStoredDocument((byte[]) row[2]);
                return new OutgoingProposal(
                        stringValue(row[0]),
                        document,
                        new ProposalSignature(
                                "Ed25519",
                                stringValue(row[4]),
                                IdentityCrypto.encode(localSignature)));
            }
            throw new FederationException(409, "Ya existe una solicitud o alianza vigente con ese servidor.");
        }

        String localKeyId = localKeyId();
        UUID allianceId = UUID.randomUUID();
        Instant issuedAt = Instant.now();
        Instant expiresAt = issuedAt.plusSeconds(30L * 24 * 60 * 60);
        List<Map<String, String>> servers = new ArrayList<>(List.of(
                Map.of("serverId", localServerId.toString(), "keyId", localKeyId),
                Map.of("serverId", remoteServerId.toString(), "keyId", remote.keyId())));
        servers.sort(Comparator.comparing(server -> server.get("serverId")));
        Map<String, Object> document = Map.of(
                "schema", "jchat.federation-alliance",
                "version", 1,
                "allianceId", allianceId.toString(),
                "sequence", 1L,
                "servers", servers,
                "issuedAt", issuedAt.toString(),
                "expiresAt", expiresAt.toString(),
                "capabilities", List.of("identity-resolution-v1"),
                "policy", Map.of(
                        "inbound", "allowlist",
                        "outbound", "allowlist",
                        "relayEncryptedEnvelopes", false));
        byte[] canonicalDocument = new FederationCanonicalJson(objectMapper).encode(document);
        byte[] documentHash = sha256(canonicalDocument);
        FederationServerSigningService.SignedValue signed =
                serverSigning.sign(ALLIANCE_DOMAIN, canonicalDocument);
        entityManager.createNativeQuery("""
                INSERT INTO public.federacion_alianzas_v1 (
                    alianza_id, servidor_local_id, servidor_remoto_id, secuencia,
                    documento_canonico, huella_documento, identificador_clave_local,
                    firma_local, capacidades, politica_federacion, estado,
                    fecha_inicio, fecha_expiracion)
                VALUES (
                    :allianceId, :localId, :remoteId, 1,
                    :document, :hash, :keyId, :signature,
                    CAST(:capabilities AS jsonb), CAST(:policy AS jsonb),
                    'PENDING', :issuedAt, :expiresAt)
                """)
                .setParameter("allianceId", allianceId)
                .setParameter("localId", localServerId)
                .setParameter("remoteId", remoteServerId)
                .setParameter("document", canonicalDocument)
                .setParameter("hash", documentHash)
                .setParameter("keyId", signed.keyId())
                .setParameter("signature", signed.signature())
                .setParameter("capabilities", objectMapper.writeValueAsString(List.of("identity-resolution-v1")))
                .setParameter("policy", objectMapper.writeValueAsString(Map.of(
                        "inbound", "allowlist",
                        "outbound", "allowlist",
                        "relayEncryptedEnvelopes", false)))
                .setParameter("issuedAt", OffsetDateTime.ofInstant(issuedAt, ZoneOffset.UTC))
                .setParameter("expiresAt", OffsetDateTime.ofInstant(expiresAt, ZoneOffset.UTC))
                .executeUpdate();
        return new OutgoingProposal(
                allianceId.toString(),
                document,
                new ProposalSignature("Ed25519", signed.keyId(), IdentityCrypto.encode(signed.signature())));
    }

    @Transactional
    public AllianceChange accept(String allianceIdValue) {
        UUID allianceId = parseAllianceId(allianceIdValue);
        Object[] alliance = findAllianceForUpdate(allianceId);
        String status = stringValue(alliance[4]);
        if (!"PENDING".equals(status)) {
            throw new FederationException(409, "La solicitud ya no está pendiente.");
        }
        byte[] document = (byte[]) alliance[5];
        byte[] documentHash = (byte[]) alliance[6];
        byte[] remoteSignature = (byte[]) alliance[7];
        String remoteKeyId = stringValue(alliance[8]);
        if (remoteSignature == null || remoteKeyId == null) {
            throw new FederationException(409, "La solicitud no contiene una firma remota verificable.");
        }
        verifyStoredRemoteSignature(alliance, document, documentHash, remoteSignature, remoteKeyId);

        FederationServerSigningService.SignedValue signed =
                serverSigning.sign(ALLIANCE_DOMAIN, document);
        if (!signed.serverId().equals(stringValue(alliance[1]))) {
            throw new FederationException(409, "La identidad local no coincide con la solicitud.");
        }
        entityManager.createNativeQuery("""
                UPDATE public.federacion_alianzas_v1
                SET identificador_clave_local = :keyId,
                    firma_local = :signature,
                    estado = 'ACTIVE',
                    fecha_actualizacion = now()
                WHERE alianza_id = :allianceId
                """)
                .setParameter("keyId", signed.keyId())
                .setParameter("signature", signed.signature())
                .setParameter("allianceId", allianceId)
                .executeUpdate();
        return new AllianceChange(allianceId.toString(), "ACTIVE");
    }

    @Transactional
    public AcceptanceDelivery acceptanceDelivery(String allianceIdValue) {
        UUID allianceId = parseAllianceId(allianceIdValue);
        @SuppressWarnings("unchecked")
        List<Object[]> rows = entityManager.createNativeQuery("""
                SELECT local.servidor_id, local_signature.identificador_clave_local,
                       local_signature.firma_local, remote.url_base
                FROM public.federacion_alianzas_v1 local_signature
                JOIN public.servidor_instancia local
                  ON local.servidor_id = local_signature.servidor_local_id
                JOIN public.federacion_servidores remote
                  ON remote.servidor_id = local_signature.servidor_remoto_id
                WHERE local_signature.alianza_id = :allianceId
                  AND local_signature.estado = 'ACTIVE'
                  AND local_signature.firma_local IS NOT NULL
                  AND local_signature.firma_remota IS NOT NULL
                """)
                .setParameter("allianceId", allianceId)
                .getResultList();
        if (rows.isEmpty()) {
            throw new FederationException(409, "La alianza no está lista para sincronizar su aceptación.");
        }
        Object[] row = rows.get(0);
        return new AcceptanceDelivery(
                stringValue(row[3]),
                stringValue(row[0]),
                stringValue(row[1]),
                IdentityCrypto.encode((byte[]) row[2]));
    }

    @Transactional
    public AcceptanceResult receiveAcceptance(String allianceIdValue, String serverIdValue, String keyId, String value) {
        UUID allianceId = parseAllianceId(allianceIdValue);
        UUID serverId = parseUuid(serverIdValue, "La identidad del firmante no es válida.");
        Object[] alliance = findAllianceForUpdate(allianceId);
        UUID expectedRemoteId = UUID.fromString(stringValue(alliance[2]));
        if (!serverId.equals(expectedRemoteId) || keyId == null || keyId.isBlank() || value == null) {
            throw new FederationException(400, "La aceptación no corresponde a esta solicitud.");
        }

        byte[] remoteSignature;
        try {
            remoteSignature = IdentityCrypto.decodeSignature(value);
        } catch (IllegalArgumentException exception) {
            throw new FederationException(400, "La firma de aceptación no es válida.");
        }
        String status = stringValue(alliance[4]);
        byte[] existingSignature = (byte[]) alliance[7];
        String existingKeyId = stringValue(alliance[8]);
        if ("ACTIVE".equals(status)
                && existingSignature != null
                && keyId.equals(existingKeyId)
                && java.security.MessageDigest.isEqual(remoteSignature, existingSignature)) {
            return new AcceptanceResult(allianceId.toString(), "ACTIVE");
        }
        if (!"PENDING".equals(status)
                || alliance[9] == null
                || existingSignature != null
                || existingKeyId != null) {
            throw new FederationException(409, "La solicitud no está pendiente de aceptación.");
        }
        try {
            verifyRemoteKey(expectedRemoteId, keyId, (byte[]) alliance[5], remoteSignature);
        } catch (FederationException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new IllegalStateException("No se pudo verificar la firma de aceptación.", exception);
        }
        entityManager.createNativeQuery("""
                UPDATE public.federacion_alianzas_v1
                SET identificador_clave_remota = :keyId,
                    firma_remota = :signature,
                    estado = 'ACTIVE',
                    fecha_actualizacion = now()
                WHERE alianza_id = :allianceId
                """)
                .setParameter("keyId", keyId)
                .setParameter("signature", remoteSignature)
                .setParameter("allianceId", allianceId)
                .executeUpdate();
        return new AcceptanceResult(allianceId.toString(), "ACTIVE");
    }

    @Transactional
    public AllianceChange revoke(String allianceIdValue, String reasonCode) {
        if (!Set.of("ADMIN_REVOKED", "POLICY_CHANGE", "SECURITY_CONCERN").contains(reasonCode)) {
            throw new FederationException(400, "El motivo de revocación no es válido.");
        }
        UUID allianceId = parseAllianceId(allianceIdValue);
        Object[] alliance = findAllianceForUpdate(allianceId);
        String status = stringValue(alliance[4]);
        if ("REVOKED".equals(status)) {
            return new AllianceChange(allianceId.toString(), "REVOKED");
        }
        if ("EXPIRED".equals(status)) {
            throw new FederationException(409, "Una alianza vencida no se puede revocar.");
        }

        String localServerId = serverSigning.localServerId();
        if (!localServerId.equals(stringValue(alliance[1]))) {
            throw new FederationException(409, "La identidad local no coincide con la alianza.");
        }
        long sequence = nextLocalEventSequence(allianceId);
        Map<String, Object> event = Map.of(
                "allianceId", allianceId.toString(),
                "issuedAt", java.time.Instant.now().toString(),
                "issuerServerId", localServerId,
                "reasonCode", reasonCode,
                "schema", "jchat.federation-alliance-event",
                "sequence", sequence,
                "type", "REVOKED");
        byte[] canonicalEvent = new FederationCanonicalJson(objectMapper).encode(event);
        FederationServerSigningService.SignedValue signed =
                serverSigning.sign(EVENT_DOMAIN, canonicalEvent);
        entityManager.createNativeQuery("""
                INSERT INTO public.federacion_eventos_alianza_v1 (
                    evento_id, alianza_id, lado_emisor, secuencia, tipo_evento,
                    identificador_clave_emisor, documento_canonico, firma, fecha_evento)
                VALUES (
                    :eventId, :allianceId, 'LOCAL', :sequence, 'REVOKED',
                    :keyId, :document, :signature, now())
                """)
                .setParameter("eventId", UUID.randomUUID())
                .setParameter("allianceId", allianceId)
                .setParameter("sequence", sequence)
                .setParameter("keyId", signed.keyId())
                .setParameter("document", canonicalEvent)
                .setParameter("signature", signed.signature())
                .executeUpdate();
        entityManager.createNativeQuery("""
                UPDATE public.federacion_alianzas_v1
                SET estado = 'REVOKED', fecha_actualizacion = now()
                WHERE alianza_id = :allianceId
                """)
                .setParameter("allianceId", allianceId)
                .executeUpdate();
        return new AllianceChange(allianceId.toString(), "REVOKED");
    }

    private ValidatedProposal validateProposal(Proposal proposal) {
        if (proposal == null || proposal.document() == null
                || proposal.signature() == null || proposal.senderDescriptor() == null) {
            throw new FederationException(400, "La propuesta de alianza está incompleta.");
        }
        FederationRemoteServerClient.RemoteServer sender;
        try {
            sender = remoteServerClient.verifyDescriptor(proposal.senderDescriptor());
        } catch (FederationRemoteServerClient.RemoteServerException exception) {
            throw new FederationException(exception.status(), exception.getMessage());
        }
        Map<String, Object> document = proposal.document();
        if (!DOCUMENT_FIELDS.equals(document.keySet())
                || !"jchat.federation-alliance".equals(document.get("schema"))
                || integerValue(document.get("version")) != 1L) {
            throw new FederationException(400, "El documento de alianza no cumple la versión 1.");
        }

        UUID allianceId = parseUuid(document.get("allianceId"), "El identificador de alianza no es válido.");
        long sequence = integerValue(document.get("sequence"));
        if (sequence != 1L) {
            throw new FederationException(400, "Una propuesta nueva debe iniciar con secuencia 1.");
        }
        Instant issuedAt = instantValue(document.get("issuedAt"));
        Instant expiresAt = instantValue(document.get("expiresAt"));
        Instant now = Instant.now();
        if (!expiresAt.isAfter(now) || !expiresAt.isAfter(issuedAt)
                || issuedAt.isAfter(now.plusSeconds(300))) {
            throw new FederationException(400, "El período de vigencia de la alianza no es válido.");
        }

        List<String> capabilities = stringList(document.get("capabilities"));
        if (!Set.of("identity-resolution-v1").containsAll(capabilities)) {
            throw new FederationException(400, "La propuesta contiene capacidades no admitidas.");
        }
        Map<String, Object> policy = validatePolicy(document.get("policy"));
        List<?> servers = document.get("servers") instanceof List<?> list ? list : List.of();
        if (servers.size() != 2) {
            throw new FederationException(400, "La alianza debe incluir exactamente dos servidores.");
        }
        List<ServerKey> serverKeys = new ArrayList<>(2);
        for (Object serverValue : servers) {
            if (!(serverValue instanceof Map<?, ?> server)
                    || !(server.get("serverId") instanceof String serverId)
                    || !(server.get("keyId") instanceof String keyId)
                    || server.size() != 2) {
                throw new FederationException(400, "Los datos de los servidores de la alianza no son válidos.");
            }
            serverKeys.add(new ServerKey(parseUuid(serverId, "El serverId no es válido."), keyId));
        }
        List<UUID> receivedOrder = serverKeys.stream().map(ServerKey::serverId).toList();
        serverKeys.sort(Comparator.comparing(server -> server.serverId().toString()));
        if (!receivedOrder.equals(serverKeys.stream().map(ServerKey::serverId).toList())) {
            throw new FederationException(400, "Los servidores del documento deben estar ordenados por UUID.");
        }
        if (serverKeys.get(0).serverId().equals(serverKeys.get(1).serverId())) {
            throw new FederationException(400, "La alianza debe vincular dos servidores distintos.");
        }

        Object[] local = localServer();
        UUID localServerId = UUID.fromString(stringValue(local[0]));
        ServerKey remote = serverKeys.stream()
                .filter(key -> !key.serverId().equals(localServerId))
                .findFirst()
                .orElseThrow(() -> new FederationException(400, "La propuesta no identifica un servidor remoto."));
        if (!remote.serverId().toString().equals(sender.serverId())
                || !remote.keyId().equals(sender.keyId())) {
            throw new FederationException(400, "La identidad firmante no coincide con los servidores de la alianza.");
        }
        if (serverKeys.stream().noneMatch(key -> key.serverId().equals(localServerId))) {
            throw new FederationException(400, "La propuesta no incluye a este servidor.");
        }

        ProposalSignature signature = proposal.signature();
        if (!"Ed25519".equals(signature.algorithm())
                || !remote.keyId().equals(signature.keyId())
                || signature.value() == null) {
            throw new FederationException(400, "La firma de propuesta no coincide con el servidor remoto.");
        }
        byte[] canonicalDocument = new FederationCanonicalJson(objectMapper).encode(document);
        byte[] signatureBytes;
        try {
            signatureBytes = IdentityCrypto.decodeSignature(signature.value());
            byte[] documentHash = IdentityCrypto.sha256(canonicalDocument);
        if (!IdentityCrypto.verify(
                sender.publicKey(),
                concat(ALLIANCE_DOMAIN.getBytes(java.nio.charset.StandardCharsets.UTF_8), canonicalDocument),
                signatureBytes)) {
            throw new FederationException(400, "La firma de propuesta no es válida.");
        }
            return new ValidatedProposal(
                    allianceId,
                    localServerId,
                    remote.serverId(),
                sender,
                    sequence,
                    canonicalDocument,
                    documentHash,
                    remote.keyId(),
                    signatureBytes,
                    capabilities,
                    policy,
                    issuedAt,
                    expiresAt);
        } catch (IllegalArgumentException exception) {
            throw new FederationException(400, "La firma de propuesta tiene un formato inválido.");
        } catch (FederationException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new IllegalStateException("No se pudo verificar la propuesta de alianza.", exception);
        }
    }

    private void verifyStoredRemoteSignature(
            Object[] alliance,
            byte[] document,
            byte[] documentHash,
            byte[] signature,
            String keyId) {
        try {
            if (!java.security.MessageDigest.isEqual(IdentityCrypto.sha256(document), documentHash)) {
                throw new FederationException(409, "La huella del documento de alianza no coincide.");
            }
            verifyRemoteKey(UUID.fromString(stringValue(alliance[2])), keyId, document, signature);
        } catch (FederationException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new IllegalStateException("No se pudo verificar la firma de la solicitud.", exception);
        }
    }

    private void verifyRemoteKey(UUID serverId, String keyId, byte[] document, byte[] signature)
            throws Exception {
        @SuppressWarnings("unchecked")
        List<?> keys = entityManager.createNativeQuery("""
                SELECT key.clave_publica, key.algoritmo
                FROM public.federacion_claves_servidor key
                JOIN public.federacion_servidores server
                  ON server.servidor_id = key.servidor_id
                WHERE key.servidor_id = :serverId
                  AND key.identificador_clave = :keyId
                  AND key.estado = 'ACTIVE'
                  AND server.estado = 'ACTIVE'
                  AND server.nivel_confianza IN ('KNOWN', 'TRUSTED')
                """)
                .setParameter("serverId", serverId)
                .setParameter("keyId", keyId)
                .getResultList();
        if (keys.isEmpty()) {
            throw new FederationException(403, "El servidor remoto no tiene una clave de confianza activa.");
        }
        Object[] row = (Object[]) keys.get(0);
        if (!"Ed25519".equals(stringValue(row[1]))
                || !IdentityCrypto.verify(
                        (byte[]) row[0],
                        concat(ALLIANCE_DOMAIN.getBytes(java.nio.charset.StandardCharsets.UTF_8), document),
                        signature)) {
            throw new FederationException(400, "La firma de la alianza no es válida.");
        }
    }

    private Object[] findAllianceForUpdate(UUID allianceId) {
        @SuppressWarnings("unchecked")
        List<Object[]> rows = entityManager.createNativeQuery("""
                SELECT a.alianza_id, a.servidor_local_id, a.servidor_remoto_id,
                       a.servidor_remoto_id, a.estado, a.documento_canonico,
                       a.huella_documento, a.firma_remota, a.identificador_clave_remota,
                       a.firma_local, a.identificador_clave_local
                FROM public.federacion_alianzas_v1 a
                WHERE a.alianza_id = :allianceId
                  AND a.servidor_local_id = (
                      SELECT local.servidor_id
                      FROM public.servidor_instancia local
                      WHERE local.instancia_unica = TRUE
                  )
                FOR UPDATE
                """)
                .setParameter("allianceId", allianceId)
                .getResultList();
        if (rows.isEmpty()) {
            throw new FederationException(404, "No se encontró la alianza.");
        }
        return rows.get(0);
    }

    private long nextLocalEventSequence(UUID allianceId) {
        Object value = entityManager.createNativeQuery("""
                SELECT COALESCE(MAX(secuencia), 0) + 1
                FROM public.federacion_eventos_alianza_v1
                WHERE alianza_id = :allianceId AND lado_emisor = 'LOCAL'
                """)
                .setParameter("allianceId", allianceId)
                .getSingleResult();
        return ((Number) value).longValue();
    }

    private Object[] localServer() {
        @SuppressWarnings("unchecked")
        List<Object[]> rows = entityManager.createNativeQuery("""
                SELECT servidor_id, federacion_habilitada
                FROM public.servidor_instancia
                WHERE instancia_unica = TRUE
                """).getResultList();
        if (rows.isEmpty()) {
            throw new FederationException(409, "La identidad de este servidor no está configurada.");
        }
        if (!Boolean.TRUE.equals(rows.get(0)[1])) {
            throw new FederationException(409, "La federación está deshabilitada en este servidor.");
        }
        return rows.get(0);
    }

    private String localKeyId() {
        @SuppressWarnings("unchecked")
        List<?> ids = entityManager.createNativeQuery(
                        "SELECT identificador_clave_actual FROM public.servidor_instancia "
                                + "WHERE instancia_unica = TRUE")
                .getResultList();
        if (ids.isEmpty() || ids.get(0) == null || ids.get(0).toString().isBlank()) {
            throw new FederationException(409, "La clave de firma de este servidor no está configurada.");
        }
        return ids.get(0).toString();
    }

    private void registerRemoteServer(FederationRemoteServerClient.RemoteServer remote) {
        String domain = remote.origin().getRawAuthority();
        byte[] canonicalDescriptor = new FederationCanonicalJson(objectMapper).encode(remote.descriptor());
        byte[] descriptorSignature = IdentityCrypto.decodeSignature(remote.signature().value());
        byte[] fingerprint = sha256(remote.publicKey());
        String title = stringValue(((Map<?, ?>) remote.descriptor().get("profile")).get("title"));
        @SuppressWarnings("unchecked")
        List<Object[]> existing = entityManager.createNativeQuery("""
                SELECT servidor_id, url_base, clave_publica_servidor, estado, nivel_confianza,
                       identificador_clave_actual
                FROM public.federacion_servidores
                WHERE servidor_id = :serverId OR dominio_canonico = :domain
                """)
                .setParameter("serverId", UUID.fromString(remote.serverId()))
                .setParameter("domain", domain)
                .getResultList();
        if (existing.size() > 1) {
            throw new FederationException(409, "La identidad remota ya está asociada con otro servidor.");
        }
        if (!existing.isEmpty()) {
            Object[] row = existing.get(0);
            if (!remote.serverId().equals(stringValue(row[0]))
                    || !java.security.MessageDigest.isEqual(remote.publicKey(), (byte[]) row[2])
                    || "BLOCKED".equals(stringValue(row[3]))
                    || "SUSPENDED".equals(stringValue(row[3]))
                    || !remote.keyId().equals(stringValue(row[5]))) {
                throw new FederationException(409, "La identidad del servidor cambió o está bloqueada.");
            }
            entityManager.createNativeQuery("""
                    UPDATE public.federacion_servidores
                    SET dominio_canonico = :domain,
                        url_base = :origin,
                        nivel_confianza = CASE
                            WHEN nivel_confianza = 'UNTRUSTED' THEN 'KNOWN'
                            ELSE nivel_confianza
                        END,
                        estado = CASE WHEN estado = 'PENDING' THEN 'ACTIVE' ELSE estado END,
                        documento_canonico = :descriptor,
                        firma_documento = :descriptorSignature,
                        nombre_visible = :title,
                        fecha_verificacion = now(),
                        fecha_ultima_actividad = now(),
                        fecha_actualizacion = now()
                    WHERE servidor_id = :serverId
                    """)
                    .setParameter("serverId", UUID.fromString(remote.serverId()))
                    .setParameter("domain", domain)
                    .setParameter("origin", remote.origin().toString())
                    .setParameter("descriptor", canonicalDescriptor)
                    .setParameter("descriptorSignature", descriptorSignature)
                    .setParameter("title", title)
                    .executeUpdate();
            return;
        }

        entityManager.createNativeQuery("""
                INSERT INTO public.federacion_servidores (
                    servidor_id, dominio_canonico, url_base, clave_publica_servidor,
                    algoritmo_clave, huella, identificador_clave_actual,
                    documento_canonico, firma_documento, fecha_verificacion,
                    nombre_visible, estado, nivel_confianza)
                VALUES (
                    :serverId, :domain, :origin, :publicKey, 'Ed25519', :fingerprint,
                    :keyId, :descriptor, :descriptorSignature, now(),
                    :title, 'ACTIVE', 'KNOWN')
                """)
                .setParameter("serverId", UUID.fromString(remote.serverId()))
                .setParameter("domain", domain)
                .setParameter("origin", remote.origin().toString())
                .setParameter("publicKey", remote.publicKey())
                .setParameter("fingerprint", fingerprint)
                .setParameter("keyId", remote.keyId())
                .setParameter("descriptor", canonicalDescriptor)
                .setParameter("descriptorSignature", descriptorSignature)
                .setParameter("title", title)
                .executeUpdate();
        entityManager.createNativeQuery("""
                INSERT INTO public.federacion_claves_servidor (
                    servidor_id, identificador_clave, algoritmo, clave_publica,
                    huella, estado, fecha_activacion)
                VALUES (:serverId, :keyId, 'Ed25519', :publicKey, :fingerprint, 'ACTIVE', now())
                """)
                .setParameter("serverId", UUID.fromString(remote.serverId()))
                .setParameter("keyId", remote.keyId())
                .setParameter("publicKey", remote.publicKey())
                .setParameter("fingerprint", fingerprint)
                .executeUpdate();
    }

    private Map<String, Object> parseStoredDocument(byte[] document) {
        try {
            Object value = STRICT_JSON_MAPPER.readValue(document, Object.class);
            if (value instanceof Map<?, ?> map) {
                @SuppressWarnings("unchecked")
                Map<String, Object> typed = (Map<String, Object>) map;
                return typed;
            }
        } catch (JacksonException exception) {
            throw new IllegalStateException("No se pudo leer la solicitud de alianza guardada.", exception);
        }
        throw new IllegalStateException("La solicitud de alianza guardada no es válida.");
    }

    private static Map<String, Object> validatePolicy(Object value) {
        if (!(value instanceof Map<?, ?> policy)
                || policy.size() != 3
                || !"allowlist".equals(policy.get("inbound"))
                || !"allowlist".equals(policy.get("outbound"))
                || !Boolean.FALSE.equals(policy.get("relayEncryptedEnvelopes"))) {
            throw new FederationException(400, "La política de federación no es compatible.");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> typed = (Map<String, Object>) policy;
        return Map.copyOf(typed);
    }

    private static List<String> stringList(Object value) {
        if (!(value instanceof List<?> list)
                || list.stream().anyMatch(item -> !(item instanceof String))) {
            throw new FederationException(400, "La lista de capacidades no es válida.");
        }
        @SuppressWarnings("unchecked")
        List<String> strings = (List<String>) list;
        if (new HashSet<>(strings).size() != strings.size()) {
            throw new FederationException(400, "La lista de capacidades contiene duplicados.");
        }
        return List.copyOf(strings);
    }

    private static long integerValue(Object value) {
        if (!(value instanceof Number number)) {
            throw new FederationException(400, "El documento de alianza contiene un número inválido.");
        }
        try {
            return Long.parseLong(number.toString());
        } catch (NumberFormatException exception) {
            throw new FederationException(400, "El documento de alianza contiene un número inválido.");
        }
    }

    private static Instant instantValue(Object value) {
        if (!(value instanceof String text)) {
            throw new FederationException(400, "La fecha del documento de alianza no es válida.");
        }
        try {
            return Instant.parse(text);
        } catch (java.time.format.DateTimeParseException exception) {
            throw new FederationException(400, "La fecha del documento de alianza no es válida.");
        }
    }

    private static UUID parseUuid(Object value, String message) {
        if (!(value instanceof String text)) throw new FederationException(400, message);
        return parseUuid(text, message);
    }

    private static UUID parseUuid(String value, String message) {
        try {
            UUID parsed = UUID.fromString(value);
            if (!parsed.toString().equals(value)) {
                throw new IllegalArgumentException();
            }
            return parsed;
        } catch (IllegalArgumentException exception) {
            throw new FederationException(400, message);
        }
    }

    private static UUID parseAllianceId(String value) {
        return parseUuid(value, "El identificador de alianza no es válido.");
    }

    private static byte[] concat(byte[] left, byte[] right) {
        byte[] joined = java.util.Arrays.copyOf(left, left.length + right.length);
        System.arraycopy(right, 0, joined, left.length, right.length);
        return joined;
    }

    private static byte[] sha256(byte[] input) {
        try {
            return IdentityCrypto.sha256(input);
        } catch (Exception exception) {
            throw new IllegalStateException("No se pudo calcular la huella de la alianza.", exception);
        }
    }

    private static String stringValue(Object value) {
        return value == null ? null : value.toString();
    }

    private record ServerKey(UUID serverId, String keyId) {
    }

    private record ValidatedProposal(
            UUID allianceId,
            UUID localServerId,
            UUID remoteServerId,
            FederationRemoteServerClient.RemoteServer remoteServer,
            long sequence,
            byte[] canonicalDocument,
            byte[] documentHash,
            String remoteKeyId,
            byte[] signature,
            List<String> capabilities,
            Map<String, Object> policy,
            Instant issuedAt,
            Instant expiresAt) {
    }

    public static final class FederationException extends RuntimeException {
        private final int status;

        public FederationException(int status, String message) {
            super(message);
            this.status = status;
        }

        public int status() {
            return status;
        }
    }
}
