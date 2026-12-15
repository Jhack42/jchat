package org.benchmark.identity;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "dispositivo_push_endpoints")
public class PushEndpoint extends PanacheEntityBase {
    @Id
    @Column(name = "endpoint_push_id", nullable = false)
    public UUID id;

    @Column(name = "dispositivo_id", nullable = false)
    public UUID deviceId;

    @Column(name = "proveedor", nullable = false, length = 20)
    public String provider;

    @Column(name = "token_cifrado", nullable = false)
    public byte[] encryptedToken;

    @Column(name = "fecha_creacion", nullable = false)
    public Instant createdAt;

    @Column(name = "fecha_actualizacion", nullable = false)
    public Instant updatedAt;

    @Column(name = "fecha_revocacion")
    public Instant revokedAt;
}
