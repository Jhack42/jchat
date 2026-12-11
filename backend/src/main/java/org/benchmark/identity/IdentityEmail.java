package org.benchmark.identity;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "identidad_correos")
public class IdentityEmail extends PanacheEntityBase {
    @Id
    @Column(name = "correo_id", nullable = false)
    public UUID id;

    @Column(name = "identidad_id", nullable = false)
    public UUID identityId;

    @Column(name = "correo", nullable = false, length = 320)
    public String email;

    @Column(name = "correo_normalizado", nullable = false, unique = true, length = 320)
    public String normalizedEmail;

    @Column(name = "es_principal", nullable = false)
    public boolean primary;

    @Column(name = "fecha_verificacion")
    public Instant verifiedAt;

    @Column(name = "fecha_agregado", nullable = false)
    public Instant addedAt;

    public IdentityEmail() {
    }
}
