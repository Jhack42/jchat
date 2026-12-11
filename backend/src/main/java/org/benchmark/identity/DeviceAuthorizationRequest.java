package org.benchmark.identity;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "solicitudes_autorizacion_dispositivo")
public class DeviceAuthorizationRequest extends PanacheEntityBase {
    @Id
    @Column(name = "solicitud_id", nullable = false)
    public UUID id;

    @Column(name = "identidad_id", nullable = false)
    public UUID identityId;

    @Column(name = "clave_firma_dispositivo_solicitante", nullable = false)
    public byte[] requestingSigningPublicKey;

    @Column(name = "clave_cifrado_dispositivo_solicitante")
    public byte[] requestingEncryptionPublicKey;

    @Column(name = "nombre_dispositivo", length = 120)
    public String deviceName;

    @Column(name = "tipo_dispositivo", nullable = false, length = 20)
    public String deviceType = "UNKNOWN";

    @Column(name = "desafio_hash", nullable = false, unique = true)
    public byte[] challengeHash;

    @Column(name = "desafio_nonce", nullable = false)
    public byte[] challengeNonce;

    @Column(name = "prueba_solicitante")
    public byte[] requesterProof;

    @Column(name = "fecha_expiracion", nullable = false)
    public Instant expiresAt;

    @Column(name = "aprobado_por_dispositivo_id")
    public UUID approvedByDeviceId;

    @Column(name = "fecha_aprobacion")
    public Instant approvedAt;

    @Column(name = "fecha_consumo")
    public Instant consumedAt;

    @Column(name = "fecha_creacion", nullable = false)
    public Instant createdAt;

    public DeviceAuthorizationRequest() {
    }
}
