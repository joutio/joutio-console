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

/** Taille de la DLQ d'un processor : une table partagée par les répliques, donc une ligne par application. */
@Entity
@Table(name = "console_dlq_stat")
@IdClass(ConsoleDlqStatEntity.Key.class)
@Getter
@Setter
@NoArgsConstructor
public class ConsoleDlqStatEntity {

    @Id
    @Column(name = "application", nullable = false)
    private String application;

    @Id
    @Column(name = "processor", nullable = false)
    private String processor;

    @Column(name = "size", nullable = false)
    private long size;

    @Column(name = "sequences", nullable = false)
    private long sequences;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Getter
    @Setter
    @NoArgsConstructor
    @EqualsAndHashCode
    public static class Key implements Serializable {
        private String application;
        private String processor;
    }
}
