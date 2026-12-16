package org.benchmark.identity;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@ApplicationScoped
public class FederationServerProfileService {
    private static final String DESCRIPTOR_DOMAIN = "JCHAT_SERVER_DESCRIPTOR_V1\n";

    @Inject
    EntityManager entityManager;

    @Inject
    ObjectMapper objectMapper;

    @Inject
    FederationServerSigningService serverSigning;

    @Inject
    FederationServerProfileImageStore imageStore;

    @Inject
    RealtimeJwtService realtimeJwt;

    public record ProfileSettings(
            String title,
            String description,
            String imageUrl,
            boolean publishTitle,
            boolean publishDescription,
            boolean publishImage,
            boolean publishUserCount,
            String updatedAt,
            String serverId,
            boolean federationEnabled,
            String signingKeyId,
            RealtimeJwtService.KeyStatus realtimeKeys) {
    }

    public record DescriptorSignature(String algorithm, String keyId, String value) {
    }

    public record PublicDescriptor(Map<String, Object> descriptor, DescriptorSignature signature) {
    }

    public record ProfileUpdate(
            String title,
            String description,
            boolean publishTitle,
            boolean publishDescription,
            boolean publishImage,
            boolean publishUserCount) {
    }

    public static final class ProfileException extends RuntimeException {
        private final int status;

        public ProfileException(int status, String message) {
            super(message);
            this.status = status;
        }

        public int status() {
            return status;
        }
    }

    @Transactional
    public ProfileSettings getSettings() {
        @SuppressWarnings("unchecked")
        List<Object[]> rows = entityManager.createNativeQuery("""
                SELECT profile.titulo, profile.descripcion,
                       profile.publicar_titulo,
                       profile.publicar_descripcion, profile.publicar_imagen,
                       profile.publicar_cantidad_usuarios, profile.fecha_actualizacion,
                       local.servidor_id, local.federacion_habilitada,
                       local.identificador_clave_actual
                FROM public.servidor_instancia local
                LEFT JOIN public.perfil_servidor profile
                  ON profile.servidor_id = local.servidor_id
                WHERE local.instancia_unica = TRUE
                """).getResultList();
        if (rows.isEmpty()) {
            throw new ProfileException(503, "La identidad de este servidor no está configurada.");
        }
        Object[] row = rows.get(0);
        return new ProfileSettings(
                stringValue(row[0]),
                stringValue(row[1]),
                imageStore.hasImage()
                        ? "/api/admin/federation/profile/image"
                        : null,
                Boolean.TRUE.equals(row[2]),
                Boolean.TRUE.equals(row[3]),
                Boolean.TRUE.equals(row[4]),
                Boolean.TRUE.equals(row[5]),
                row[6] == null ? null : row[6].toString(),
                stringValue(row[7]),
                Boolean.TRUE.equals(row[8]),
                stringValue(row[9]),
                realtimeJwt.keyStatus());
    }

    @Transactional
    public ProfileSettings generateRealtimeKeys() {
        realtimeJwt.generateKeyPair();
        return getSettings();
    }

    @Transactional
    public ProfileSettings enableFederation() {
        @SuppressWarnings("unchecked")
        List<Object[]> rows = entityManager.createNativeQuery("""
                SELECT servidor_id, clave_publica_firma, identificador_clave_actual,
                       federacion_habilitada
                FROM public.servidor_instancia
                WHERE instancia_unica = TRUE
                FOR UPDATE
                """).getResultList();
        if (rows.isEmpty()) {
            throw new ProfileException(503, "La identidad de este servidor no está configurada.");
        }

        Object[] local = rows.get(0);
        UUID serverId = UUID.fromString(local[0].toString());
        byte[] publicKey = local[1] instanceof byte[] value ? value : null;
        String keyId = stringValue(local[2]);
        boolean hasIdentity = publicKey != null || keyId != null;
        if (hasIdentity) {
            if (publicKey == null || keyId == null || keyId.isBlank()
                    || !serverSigning.configuredPrivateKeyMatches(serverId.toString(), publicKey)) {
                throw new ProfileException(
                        409,
                        "Ya existe una identidad de firma, pero su clave privada no está instalada o no coincide.");
            }
            enableLocalFederation(serverId);
            return getSettings();
        }

        if (Boolean.TRUE.equals(local[3])) {
            throw new ProfileException(409, "La federación está activa sin una identidad de firma válida.");
        }

        FederationServerSigningService.PreparedIdentity prepared =
                serverSigning.prepareLocalIdentity(serverId.toString());
        Path stagedPrivateKey = prepared.stagedPrivateKey();
        try {
            int updated = entityManager.createNativeQuery("""
                    UPDATE public.servidor_instancia
                    SET algoritmo_firma = 'Ed25519',
                        clave_publica_firma = :publicKey,
                        identificador_clave_actual = :keyId,
                        fecha_actualizacion = now()
                    WHERE servidor_id = :serverId
                      AND clave_publica_firma IS NULL
                      AND identificador_clave_actual IS NULL
                      AND federacion_habilitada = FALSE
                    """)
                    .setParameter("publicKey", prepared.publicKey())
                    .setParameter("keyId", prepared.keyId())
                    .setParameter("serverId", serverId)
                    .executeUpdate();
            if (updated != 1) {
                throw new ProfileException(409, "La identidad de este servidor cambió durante la configuración.");
            }

            entityManager.createNativeQuery("""
                    INSERT INTO public.servidor_claves_firma (
                        servidor_id, identificador_clave, algoritmo,
                        clave_publica, huella, estado, fecha_activacion)
                    VALUES (
                        :serverId, :keyId, 'Ed25519',
                        :publicKey, :fingerprint, 'ACTIVE', now())
                    """)
                    .setParameter("serverId", serverId)
                    .setParameter("keyId", prepared.keyId())
                    .setParameter("publicKey", prepared.publicKey())
                    .setParameter("fingerprint", prepared.fingerprint())
                    .executeUpdate();

            serverSigning.activateGeneratedPrivateKey(stagedPrivateKey);
            stagedPrivateKey = null;
            enableLocalFederation(serverId);
        } finally {
            if (stagedPrivateKey != null) {
                serverSigning.discardStagedPrivateKey(stagedPrivateKey);
            }
        }
        return getSettings();
    }

    private void enableLocalFederation(UUID serverId) {
        int updated = entityManager.createNativeQuery("""
                UPDATE public.servidor_instancia
                SET federacion_habilitada = TRUE,
                    fecha_actualizacion = now()
                WHERE servidor_id = :serverId
                  AND clave_publica_firma IS NOT NULL
                  AND identificador_clave_actual IS NOT NULL
                """)
                .setParameter("serverId", serverId)
                .executeUpdate();
        if (updated != 1) {
            throw new ProfileException(
                    503, "No se pudo habilitar la federación: falta la identidad o clave pública del servidor.");
        }
    }

    @Transactional
    public ProfileSettings save(ProfileUpdate update) {
        if (update == null) {
            throw new ProfileException(400, "La configuración del perfil está incompleta.");
        }
        String title = normalizeText(update.title(), 120, "El título");
        String description = normalizeText(update.description(), 1000, "La descripción");
        UUID serverId = localServerId();

        entityManager.createNativeQuery("""
                INSERT INTO public.perfil_servidor (
                    servidor_id, titulo, descripcion,
                    publicar_titulo, publicar_descripcion, publicar_imagen,
                    publicar_cantidad_usuarios, fecha_actualizacion)
                VALUES (
                    :serverId, :title, :description,
                    :publishTitle, :publishDescription, :publishImage,
                    :publishUserCount, now())
                ON CONFLICT (servidor_id) DO UPDATE SET
                    titulo = EXCLUDED.titulo,
                    descripcion = EXCLUDED.descripcion,
                    publicar_titulo = EXCLUDED.publicar_titulo,
                    publicar_descripcion = EXCLUDED.publicar_descripcion,
                    publicar_imagen = EXCLUDED.publicar_imagen,
                    publicar_cantidad_usuarios = EXCLUDED.publicar_cantidad_usuarios,
                    fecha_actualizacion = now()
                """)
                .setParameter("serverId", serverId)
                .setParameter("title", title)
                .setParameter("description", description)
                .setParameter("publishTitle", update.publishTitle())
                .setParameter("publishDescription", update.publishDescription())
                .setParameter("publishImage", update.publishImage())
                .setParameter("publishUserCount", update.publishUserCount())
                .executeUpdate();
        return getSettings();
    }

    @Transactional
    public ProfileSettings uploadImage(String dataUrl) {
        imageStore.saveDataUrl(dataUrl);
        UUID serverId = localServerId();
        entityManager.createNativeQuery("""
                INSERT INTO public.perfil_servidor (servidor_id, imagen_url, fecha_actualizacion)
                VALUES (:serverId, :imageName, now())
                ON CONFLICT (servidor_id) DO UPDATE SET
                    imagen_url = EXCLUDED.imagen_url,
                    fecha_actualizacion = now()
                """)
                .setParameter("serverId", serverId)
                .setParameter("imageName", FederationServerProfileImageStore.FILE_NAME)
                .executeUpdate();
        return getSettings();
    }

    @Transactional
    public PublicDescriptor publicDescriptor(String requestedOrigin) {
        URI origin;
        try {
            origin = FederationRemoteServerClient.canonicalOrigin(requestedOrigin);
        } catch (FederationRemoteServerClient.RemoteServerException exception) {
            throw new ProfileException(exception.status(), exception.getMessage());
        }

        @SuppressWarnings("unchecked")
        List<Object[]> rows = entityManager.createNativeQuery("""
                SELECT servidor_id, clave_publica_firma,
                       identificador_clave_actual, federacion_habilitada
                FROM public.servidor_instancia
                WHERE instancia_unica = TRUE
                """).getResultList();
        if (rows.isEmpty() || !Boolean.TRUE.equals(rows.get(0)[3])) {
            throw new ProfileException(503, "Este servidor no tiene habilitada la federación.");
        }

        Object[] row = rows.get(0);
        if (row[1] == null || row[2] == null || row[2].toString().isBlank()) {
            throw new ProfileException(503, "La clave pública de firma de este servidor no está configurada.");
        }
        ProfileSettings settings = getSettings();
        Map<String, Object> profile =
                buildPublicProfile(settings, publicImageUrl(origin.toString()));

        Map<String, Object> descriptor = new LinkedHashMap<>();
        descriptor.put("schema", "jchat.server-descriptor-v1");
        descriptor.put("serverId", row[0].toString());
        descriptor.put("origin", origin.toString());
        descriptor.put("keyId", row[2].toString());
        descriptor.put("publicKey", IdentityCrypto.encode((byte[]) row[1]));
        descriptor.put("profile", profile);
        byte[] canonicalDescriptor = new FederationCanonicalJson(objectMapper).encode(descriptor);
        FederationServerSigningService.SignedValue signed =
                serverSigning.sign(DESCRIPTOR_DOMAIN, canonicalDescriptor);
        return new PublicDescriptor(
                Map.copyOf(descriptor),
                new DescriptorSignature("Ed25519", signed.keyId(), IdentityCrypto.encode(signed.signature())));
    }

    @Transactional
    public Map<String, Object> publicProfile() {
        ProfileSettings settings = getSettings();
        return buildPublicProfile(
                settings,
                settings.imageUrl() == null ? null : "/api/public/server-profile/image");
    }

    @Transactional
    public Optional<byte[]> publicProfileImage() {
        @SuppressWarnings("unchecked")
        List<Object[]> rows = entityManager.createNativeQuery("""
                SELECT profile.publicar_imagen
                FROM public.servidor_instancia local
                LEFT JOIN public.perfil_servidor profile
                  ON profile.servidor_id = local.servidor_id
                WHERE local.instancia_unica = TRUE
                """).getResultList();
        if (rows.isEmpty()) {
            throw new ProfileException(503, "La identidad de este servidor no está configurada.");
        }
        if (!Boolean.TRUE.equals(rows.get(0)[0])) return Optional.empty();
        return imageStore.read();
    }

    @Transactional
    public Optional<byte[]> privateProfileImage() {
        return imageStore.read();
    }

    private Map<String, Object> buildPublicProfile(ProfileSettings settings, String imageUrl) {
        Map<String, Object> profile = new LinkedHashMap<>();
        if (settings.publishTitle() && settings.title() != null && !settings.title().isBlank()) {
            profile.put("title", settings.title());
        }
        if (settings.publishDescription()
                && settings.description() != null
                && !settings.description().isBlank()) {
            profile.put("description", settings.description());
        }
        if (settings.publishImage() && imageUrl != null) {
            profile.put("imageUrl", imageUrl);
        }
        if (settings.publishUserCount()) {
            Number count = (Number) entityManager.createNativeQuery("""
                    SELECT COUNT(*)
                    FROM public."user"
                    """).getSingleResult();
            profile.put("userCount", count.longValue());
        }
        return Map.copyOf(profile);
    }

    private UUID localServerId() {
        @SuppressWarnings("unchecked")
        List<?> ids = entityManager.createNativeQuery(
                        "SELECT servidor_id FROM public.servidor_instancia WHERE instancia_unica = TRUE")
                .getResultList();
        if (ids.isEmpty()) {
            throw new ProfileException(503, "La identidad de este servidor no está configurada.");
        }
        return UUID.fromString(ids.get(0).toString());
    }

    private static String normalizeText(String value, int maximumLength, String label) {
        if (value == null || value.isBlank()) return null;
        String normalized = value.strip();
        if (normalized.length() > maximumLength) {
            throw new ProfileException(400, label + " excede el límite de " + maximumLength + " caracteres.");
        }
        return normalized;
    }

    private static String publicImageUrl(String origin) {
        if (origin == null || origin.isBlank()) return null;
        try {
            return URI.create(origin).resolve("/api/federation/v1/profile-image").toString();
        } catch (IllegalArgumentException exception) {
            throw new ProfileException(503, "La dirección pública del servidor no es válida.");
        }
    }

    private static String stringValue(Object value) {
        return value == null ? null : value.toString();
    }
}
