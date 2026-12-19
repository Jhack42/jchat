package org.benchmark.auth;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "qr_login_challenges")
public class QrLoginChallenge extends PanacheEntityBase {
    @Id
    @Column(name = "challenge_id", length = 36)
    public String id;

    @Column(name = "qr_secret_hash", nullable = false)
    public byte[] qrSecretHash;

    @Column(name = "browser_secret_hash", nullable = false)
    public byte[] browserSecretHash;

    @Column(name = "expires_at", nullable = false)
    public Instant expiresAt;

    @Column(name = "created_at", nullable = false)
    public Instant createdAt;

    @Column(nullable = false, length = 16)
    public String status;

    @Column(name = "device_name", length = 120)
    public String deviceName;

    @Column(name = "approved_user_id")
    public Long approvedUserId;

    @Column(name = "approved_at")
    public Instant approvedAt;

    @Column(name = "consumed_at")
    public Instant consumedAt;

    @Column(name = "rejected_user_id")
    public Long rejectedUserId;

    @Column(name = "rejected_at")
    public Instant rejectedAt;

    @Column(name = "approved_mobile_session_id", length = 36)
    public String approvedMobileSessionId;

    @Column(name = "rejected_mobile_session_id", length = 36)
    public String rejectedMobileSessionId;

    @Column(name = "exchange_session_id", length = 36)
    public String exchangeSessionId;

    @Column(name = "browser_generation_id", length = 36)
    public String browserGenerationId;

    public QrLoginChallenge() {
    }

    public static QrLoginChallenge create(UUID id) {
        QrLoginChallenge challenge = new QrLoginChallenge();
        challenge.id = id.toString();
        return challenge;
    }
}
