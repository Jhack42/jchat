package org.benchmark.identity;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "identidades")
public class Identity extends PanacheEntityBase {
    @Id
    @Column(name = "identidad_id", nullable = false)
    public UUID id;

    @Column(name = "clave_publica_identidad", nullable = false, unique = true)
    public byte[] publicKey;

    @Column(name = "algoritmo_clave", nullable = false)
    public String keyAlgorithm = "Ed25519";

    @Column(name = "huella", nullable = false, unique = true)
    public byte[] fingerprint;

    @Column(name = "nombre_visible", length = 80)
    public String displayName;

    @Column(name = "estado", nullable = false)
    public String status = "ACTIVE";

    @Column(name = "fecha_creacion", nullable = false)
    public Instant createdAt;

    @Column(name = "fecha_actualizacion", nullable = false)
    public Instant updatedAt;

    public Identity() {
    }
}
