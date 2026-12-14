package org.benchmark.identity;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "desafios_alta_identidad")
public class IdentityEnrollmentChallenge extends PanacheEntityBase {
    @Id
    @Column(name = "desafio_id", nullable = false)
    public UUID id;

    @Column(name = "user_id", nullable = false)
    public Long userId;

    @Column(name = "identidad_id", nullable = false)
    public UUID identityId;

    @Column(name = "servidor_id", nullable = false)
    public UUID serverId;

    @Column(name = "dispositivo_id")
    public UUID deviceId;

    @Column(name = "clave_publica_firma_dispositivo")
    public byte[] deviceSigningPublicKey;

    @Column(name = "nonce_hash", nullable = false)
    public byte[] nonceHash;

    @Column(name = "fecha_expiracion", nullable = false)
    public Instant expiresAt;

    @Column(name = "fecha_consumo")
    public Instant consumedAt;

    public IdentityEnrollmentChallenge() {
    }
}
