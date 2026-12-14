package org.benchmark.identity;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "desafios_operacion_identidad")
public class IdentityOperationChallenge extends PanacheEntityBase {
    @Id
    @Column(name = "desafio_id", nullable = false)
    public UUID id;

    @Column(name = "user_id", nullable = false)
    public Long userId;

    @Column(name = "identidad_id", nullable = false)
    public UUID identityId;

    @Column(name = "session_jti", nullable = false, length = 36)
    public String sessionId;

    @Column(name = "operacion", nullable = false, length = 40)
    public String operation;

    @Column(name = "dispositivo_id", nullable = false)
    public UUID deviceId;

    @Column(name = "servidor_id", nullable = false)
    public UUID serverId;

    @Column(name = "nonce_hash", nullable = false, unique = true)
    public byte[] nonceHash;

    @Column(name = "nonce", nullable = false)
    public byte[] nonce;

    @Column(name = "recovery_key_id", length = 48)
    public String recoveryKeyId;

    @Column(name = "recovery_public_key")
    public byte[] recoveryPublicKey;

    @Column(name = "fecha_creacion", nullable = false)
    public Instant createdAt;

    @Column(name = "fecha_expiracion", nullable = false)
    public Instant expiresAt;

    @Column(name = "fecha_consumo")
    public Instant consumedAt;

    public IdentityOperationChallenge() {
    }
}
