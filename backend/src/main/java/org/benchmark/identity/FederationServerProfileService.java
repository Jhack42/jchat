package org.benchmark.identity;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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

    public record ProfileSettings(
            String origin,
            String title,
            String description,
            String imageUrl,
            boolean publishTitle,
            boolean publishDescription,
            boolean publishImage,
            boolean publishUserCount,
            String updatedAt) {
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
                SELECT (SELECT endpoint.url_base
                        FROM public.servidor_instancia_endpoints endpoint
                        WHERE endpoint.servidor_id = local.servidor_id
                          AND endpoint.activo = TRUE
                        ORDER BY endpoint.fecha_ultimo_contacto DESC
                        LIMIT 1),
                       profile.titulo, profile.descripcion,
                       profile.imagen_url, profile.publicar_titulo,
                       profile.publicar_descripcion, profile.publicar_imagen,
                       profile.publicar_cantidad_usuarios, profile.fecha_actualizacion
                FROM public.servidor_instancia local
                LEFT JOIN public.perfil_servidor profile
                  ON profile.servidor_id = local.servidor_id
                WHERE local.instancia_unica = TRUE
                """).getResultList();
        if (rows.isEmpty()) {
            throw new ProfileException(503, "La identidad de este servidor no está configurada.");
        }
        Object[] row = rows.get(0);
        String storedImage = stringValue(row[3]);
        String origin = stringValue(row[0]);
        return new ProfileSettings(
                origin == null ? "" : origin,
                stringValue(row[1]),
                stringValue(row[2]),
                FederationServerProfileImageStore.FILE_NAME.equals(storedImage)
                        ? publicImageUrl(origin)
                        : null,
                Boolean.TRUE.equals(row[4]),
                Boolean.TRUE.equals(row[5]),
                Boolean.TRUE.equals(row[6]),
                Boolean.TRUE.equals(row[7]),
                row[8] == null ? null : row[8].toString());
    }

    @Transactional
    public ProfileSettings save(ProfileUpdate update) {
        if (update == null) {
            throw new ProfileException(400, "La configuración del perfil está incompleta.");
        }
        String title = normalizeText(update.title(), 120, "El título");
        String description = normalizeText(update.description(), 1000, "La descripción");
        String serverId = localServerId();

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
        String serverId = localServerId();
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
    public PublicDescriptor publicDescriptor() {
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
        if (settings.origin().isBlank()) {
            throw new ProfileException(503, "Este servidor no tiene direcciones activas para federación.");
        }
        Map<String, Object> profile = new LinkedHashMap<>();
        if (settings.publishTitle() && settings.title() != null && !settings.title().isBlank()) {
            profile.put("title", settings.title());
        }
        if (settings.publishDescription()
                && settings.description() != null
                && !settings.description().isBlank()) {
            profile.put("description", settings.description());
        }
        if (settings.publishImage() && settings.imageUrl() != null) {
            profile.put("imageUrl", settings.imageUrl());
        }
        if (settings.publishUserCount()) {
            Number count = (Number) entityManager.createNativeQuery("""
                    SELECT COUNT(*)
                    FROM public."user"
                    """).getSingleResult();
            profile.put("userCount", count.longValue());
        }

        Map<String, Object> descriptor = new LinkedHashMap<>();
        descriptor.put("schema", "jchat.server-descriptor-v1");
        descriptor.put("serverId", row[0].toString());
        descriptor.put("origin", settings.origin());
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

    private String localServerId() {
        @SuppressWarnings("unchecked")
        List<?> ids = entityManager.createNativeQuery(
                        "SELECT servidor_id FROM public.servidor_instancia WHERE instancia_unica = TRUE")
                .getResultList();
        if (ids.isEmpty()) {
            throw new ProfileException(503, "La identidad de este servidor no está configurada.");
        }
        return ids.get(0).toString();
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
