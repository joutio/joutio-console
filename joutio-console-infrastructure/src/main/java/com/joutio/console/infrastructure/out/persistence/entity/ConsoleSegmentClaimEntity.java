package com.joutio.console.infrastructure.out.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import java.io.Serializable;
import java.time.Instant;

/**
 * Ligne du token store d'un service ({@code token_entry}) : qui tient le segment ({@code owner}, comparé au
 * {@code token_owner} des instances) et quand le claim a été renouvelé.
 */
@Entity
@Table(name = "console_segment_claim")
@IdClass(ConsoleSegmentClaimEntity.Key.class)
@Getter
@Setter
@NoArgsConstructor
public class ConsoleSegmentClaimEntity {

    @Id
    @Column(name = "application", nullable = false)
    private String application;

    @Id
    @Column(name = "processor", nullable = false)
    private String processor;

    @Id
    @Column(name = "segment_id", nullable = false)
    private int segmentId;

    @Column(name = "owner")
    private String owner;

    @Column(name = "claimed_at")
    private Instant claimedAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Getter
    @Setter
    @NoArgsConstructor
    @EqualsAndHashCode
    public static class Key implements Serializable {
        private String application;
        private String processor;
        private int segmentId;
    }
}
