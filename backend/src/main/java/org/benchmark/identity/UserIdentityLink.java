package org.benchmark.identity;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "vinculos_cuenta_identidad")
public class UserIdentityLink extends PanacheEntityBase {
    @Id
    @Column(name = "user_id", nullable = false)
    public Long userId;

    @Column(name = "identidad_id", nullable = false, unique = true)
    public UUID identityId;

    @Column(name = "fecha_vinculacion", nullable = false)
    public Instant linkedAt;

    public UserIdentityLink() {
    }
}
