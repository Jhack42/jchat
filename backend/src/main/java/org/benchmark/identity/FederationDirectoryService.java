package org.benchmark.identity;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;

import java.util.ArrayList;
import java.util.List;

@ApplicationScoped
public class FederationDirectoryService {
    @Inject
    EntityManager entityManager;

    public record KnownServer(
            String serverId,
            String domain,
            String baseUrl,
            String displayName,
            String status,
            String trustLevel,
            String lastVerifiedAt,
            String lastActivityAt,
            String allianceId,
            String allianceStatus,
            String allianceExpiresAt) {
    }

    @Transactional
    public List<KnownServer> listKnownServers() {
        @SuppressWarnings("unchecked")
        List<Object[]> rows = entityManager.createNativeQuery("""
                SELECT s.servidor_id, s.dominio_canonico, s.url_base, s.nombre_visible,
                       s.estado, s.nivel_confianza, s.fecha_verificacion,
                       s.fecha_ultima_actividad, a.alianza_id, a.estado, a.fecha_expiracion
                FROM public.federacion_servidores s
                LEFT JOIN LATERAL (
                    SELECT alliance.alianza_id, alliance.estado, alliance.fecha_expiracion
                    FROM public.federacion_alianzas_v1 alliance
                    WHERE alliance.servidor_remoto_id = s.servidor_id
                      AND alliance.servidor_local_id = (
                          SELECT local.servidor_id
                          FROM public.servidor_instancia local
                          WHERE local.instancia_unica = TRUE
                      )
                    ORDER BY alliance.fecha_creacion DESC
                    LIMIT 1
                ) a ON TRUE
                ORDER BY s.fecha_primer_contacto DESC, s.dominio_canonico
                """).getResultList();

        List<KnownServer> servers = new ArrayList<>(rows.size());
        for (Object[] row : rows) {
            servers.add(new KnownServer(
                    stringValue(row[0]),
                    stringValue(row[1]),
                    stringValue(row[2]),
                    stringValue(row[3]),
                    stringValue(row[4]),
                    stringValue(row[5]),
                    stringValue(row[6]),
                    stringValue(row[7]),
                    stringValue(row[8]),
                    stringValue(row[9]),
                    stringValue(row[10])));
        }
        return List.copyOf(servers);
    }

    private static String stringValue(Object value) {
        return value == null ? null : value.toString();
    }
}
