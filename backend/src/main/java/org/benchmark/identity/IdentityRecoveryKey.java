package org.benchmark.identity;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "identidad_claves_recuperacion")
public class IdentityRecoveryKey extends PanacheEntityBase {
    @Id
    @Column(name = "recovery_key_id", nullable = false)
    public UUID id;

    @Column(name = "identidad_id", nullable = false)
    public UUID identityId;

    @Column(name = "key_id", nullable = false, length = 48)
    public String keyId;

    @Column(name = "clave_publica", nullable = false)
    public byte[] publicKey;

    @Column(name = "version_protocolo", nullable = false)
    public short protocolVersion;

    @Column(name = "estado", nullable = false, length = 16)
    public String status;

    @Column(name = "fecha_registro", nullable = false)
    public Instant registeredAt;

    @Column(name = "fecha_revocacion")
    public Instant revokedAt;

    public IdentityRecoveryKey() {
    }
}
