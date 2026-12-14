package org.benchmark.auth;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;
import java.util.UUID;

@Entity
@Table(name = "auth_sessions")
public class AuthSession extends PanacheEntityBase {
    @Id
    @Column(name = "jti", length = 36)
    public String id;

    @Column(name = "user_id", nullable = false)
    public Long userId;

    @Column(name = "identidad_id")
    public UUID identityId;

    @Column(name = "dispositivo_id")
    public UUID deviceId;

    @Column(name = "expires_at", nullable = false)
    public LocalDateTime expiresAt;

    @Column(nullable = false)
    public boolean revoked;

    @Column(name = "device_name", length = 120)
    public String deviceName;

    @Column(name = "device_type", length = 20)
    public String deviceType;

    @Column(name = "created_at", nullable = false)
    public LocalDateTime createdAt;

    public AuthSession() {
    }
}
