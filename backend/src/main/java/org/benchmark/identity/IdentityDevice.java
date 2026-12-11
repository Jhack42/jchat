package org.benchmark.identity;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "identidad_dispositivos")
public class IdentityDevice extends PanacheEntityBase {
    @Id
    @Column(name = "dispositivo_id", nullable = false)
    public UUID id;

    @Column(name = "identidad_id", nullable = false)
    public UUID identityId;

    @Column(name = "clave_publica_firma_dispositivo", nullable = false)
    public byte[] signingPublicKey;

    @Column(name = "clave_publica_cifrado_dispositivo")
    public byte[] encryptionPublicKey;

    @Column(name = "algoritmo_firma", nullable = false)
    public String signingAlgorithm = "Ed25519";

    @Column(name = "nombre_dispositivo", length = 120)
    public String name;

    @Column(name = "tipo_dispositivo", nullable = false, length = 20)
    public String type = "UNKNOWN";

    @Column(name = "estado", nullable = false)
    public String status = "PENDING";

    @Column(name = "autorizado_por_dispositivo_id")
    public UUID authorizedByDeviceId;

    @Column(name = "fecha_autorizacion")
    public Instant authorizedAt;

    @Column(name = "fecha_creacion", nullable = false)
    public Instant createdAt;

    @Column(name = "fecha_revocacion")
    public Instant revokedAt;

    public IdentityDevice() {
    }
}
