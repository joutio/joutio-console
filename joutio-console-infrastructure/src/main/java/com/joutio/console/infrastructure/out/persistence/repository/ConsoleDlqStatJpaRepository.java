package com.joutio.console.infrastructure.out.persistence.repository;

import com.joutio.console.infrastructure.out.persistence.entity.ConsoleDlqStatEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.time.Instant;
import java.util.List;

public interface ConsoleDlqStatJpaRepository extends JpaRepository<ConsoleDlqStatEntity, ConsoleDlqStatEntity.Key> {

    /** Écriture idempotente : les répliques d'une application rapportent la même file. */
    @Modifying
    @Query(value = """
            insert into console_dlq_stat (application, processor, size, sequences, updated_at)
            values (:application, :processor, :size, :sequences, :updatedAt)
            on conflict (application, processor)
            do update set size = excluded.size, sequences = excluded.sequences, updated_at = excluded.updated_at
            """, nativeQuery = true)
    void upsert(@Param("application") String application, @Param("processor") String processor,
                @Param("size") long size, @Param("sequences") long sequences, @Param("updatedAt") Instant updatedAt);

    @Modifying
    @Query("delete from ConsoleDlqStatEntity e where e.application = :application and e.processor = :processor")
    void deleteByApplicationAndProcessor(@Param("application") String application,
                                         @Param("processor") String processor);

    /** Files des applications qui n'ont plus aucune instance. */
    @Modifying
    @Query("delete from ConsoleDlqStatEntity e where e.application not in "
            + "(select i.application from ConsoleInstanceEntity i)")
    int deleteOrphans();

    List<ConsoleDlqStatEntity> findAllByOrderByApplicationAscProcessorAsc();
}
