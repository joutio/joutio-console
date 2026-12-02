package com.joutio.console.infrastructure.out.persistence.repository;

import com.joutio.console.infrastructure.out.persistence.entity.ConsoleSegmentClaimEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.time.Instant;
import java.util.Collection;
import java.util.List;

public interface ConsoleSegmentClaimJpaRepository
        extends JpaRepository<ConsoleSegmentClaimEntity, ConsoleSegmentClaimEntity.Key> {

    /** Écriture idempotente : les répliques d'une application lisent le même token store. */
    @Modifying
    @Query(value = """
            insert into console_segment_claim (application, processor, segment_id, owner, claimed_at, updated_at)
            values (:application, :processor, :segmentId, :owner, :claimedAt, :updatedAt)
            on conflict (application, processor, segment_id)
            do update set owner = excluded.owner, claimed_at = excluded.claimed_at, updated_at = excluded.updated_at
            """, nativeQuery = true)
    void upsert(@Param("application") String application, @Param("processor") String processor,
                @Param("segmentId") int segmentId, @Param("owner") String owner,
                @Param("claimedAt") Instant claimedAt, @Param("updatedAt") Instant updatedAt);

    /** Segments disparus du token store (fusion, reset). */
    @Modifying
    @Query("delete from ConsoleSegmentClaimEntity e where e.application = :application "
            + "and e.processor = :processor and e.segmentId not in :segments")
    void deleteOthers(@Param("application") String application, @Param("processor") String processor,
                      @Param("segments") Collection<Integer> segments);

    @Modifying
    @Query("delete from ConsoleSegmentClaimEntity e where e.application not in "
            + "(select i.application from ConsoleInstanceEntity i)")
    int deleteOrphans();

    List<ConsoleSegmentClaimEntity> findAllByApplicationAndProcessorOrderBySegmentIdAsc(String application,
                                                                                       String processor);

    List<ConsoleSegmentClaimEntity> findAll();
}
