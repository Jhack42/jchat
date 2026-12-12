package org.benchmark.auth;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

@Entity
@Table(name = "google_oauth_settings", schema = "public")
public class GoogleOAuthSettings {
    @Id
    @Column(name = "id")
    public Integer id;

    @Column(name = "enabled", nullable = false)
    public boolean enabled;

    @Column(name = "client_id", nullable = false, length = 512)
    public String clientId;

    @Column(name = "client_secret_ciphertext", columnDefinition = "TEXT")
    public String clientSecretCiphertext;

    @Column(name = "updated_by")
    public Long updatedBy;

    @Column(name = "updated_at", nullable = false)
    public LocalDateTime updatedAt;

    @PrePersist
    void beforeInsert() {
        updatedAt = LocalDateTime.now();
    }

    @PreUpdate
    void beforeUpdate() {
        updatedAt = LocalDateTime.now();
    }
}
