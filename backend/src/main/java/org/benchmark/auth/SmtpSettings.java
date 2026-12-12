package org.benchmark.auth;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

@Entity
@Table(name = "smtp_settings", schema = "public")
public class SmtpSettings {
    @Id
    @Column(name = "id")
    public Integer id;

    @Column(name = "sender_address", nullable = false, length = 320)
    public String senderAddress;

    @Column(name = "host", nullable = false, length = 255)
    public String host;

    @Column(name = "port", nullable = false)
    public int port;

    @Column(name = "username", nullable = false, length = 320)
    public String username;

    @Column(name = "password_ciphertext", columnDefinition = "TEXT")
    public String passwordCiphertext;

    @Column(name = "start_tls", nullable = false, length = 16)
    public String startTls;

    @Column(name = "timeout_seconds", nullable = false)
    public int timeoutSeconds;

    @Column(name = "mock", nullable = false)
    public boolean mock;

    @Column(name = "login_mode", nullable = false, length = 16)
    public String loginMode;

    @Column(name = "tls", nullable = false)
    public boolean tls;

    @Column(name = "auth_methods", nullable = false, length = 256)
    public String authMethods;

    @Column(name = "verification_enabled", nullable = false)
    public boolean verificationEnabled;

    @Column(name = "smtp_tested", nullable = false)
    public boolean smtpTested;

    @Column(name = "smtp_tested_at")
    public LocalDateTime smtpTestedAt;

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
