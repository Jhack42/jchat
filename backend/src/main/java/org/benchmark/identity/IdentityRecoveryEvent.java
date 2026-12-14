package org.benchmark.identity;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "identidad_eventos_recuperacion")
public class IdentityRecoveryEvent extends PanacheEntityBase {
    @Id
    @Column(name = "evento_id", nullable = false)
    public UUID id;

    @Column(name = "identidad_id", nullable = false)
    public UUID identityId;

    @Column(name = "key_id", nullable = false, length = 48)
    public String recoveryKeyId;

    @Column(name = "tipo_evento", nullable = false, length = 24)
    public String eventType;

    @Column(name = "desafio_id", nullable = false, unique = true)
    public UUID challengeId;

    @Column(name = "identity_key_id", nullable = false, length = 48)
    public String identityKeyId;

    @Column(name = "identity_public_key", nullable = false)
    public byte[] identityPublicKey;

    @Column(name = "device_public_key", nullable = false)
    public byte[] devicePublicKey;

    @Column(name = "signed_context", nullable = false)
    public byte[] signedContext;

    @Column(name = "firma_identidad", nullable = false)
    public byte[] identitySignature;

    @Column(name = "firma_dispositivo", nullable = false)
    public byte[] deviceSignature;

    @Column(name = "firma_recuperacion")
    public byte[] recoverySignature;

    @Column(name = "version_protocolo", nullable = false)
    public short protocolVersion;

    @Column(name = "fecha_evento", nullable = false)
    public Instant occurredAt;

    public IdentityRecoveryEvent() {
    }
}
