package com.joutio.console.application.service;

import com.joutio.console.infrastructure.out.persistence.entity.ConsoleInstanceEntity;
import com.joutio.console.infrastructure.out.persistence.entity.ConsoleProcessorEntity;
import com.joutio.console.infrastructure.out.persistence.entity.ConsoleSegmentClaimEntity;
import com.joutio.console.infrastructure.out.persistence.entity.ConsoleSegmentEntity;
import com.joutio.console.infrastructure.out.persistence.repository.ConsoleInstanceJpaRepository;
import com.joutio.console.infrastructure.out.persistence.repository.ConsoleProcessorJpaRepository;
import com.joutio.console.infrastructure.out.persistence.repository.ConsoleSegmentClaimJpaRepository;
import com.joutio.console.infrastructure.out.persistence.repository.ConsoleSegmentJpaRepository;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ProcessorClusterServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-02T12:00:00Z");
    private static final String APP = "joutio-game";
    private static final String NAME = "game-projection";

    private final ConsoleInstanceJpaRepository instances = mock(ConsoleInstanceJpaRepository.class);
    private final ConsoleProcessorJpaRepository processors = mock(ConsoleProcessorJpaRepository.class);
    private final ConsoleSegmentJpaRepository segments = mock(ConsoleSegmentJpaRepository.class);
    private final ConsoleSegmentClaimJpaRepository claims = mock(ConsoleSegmentClaimJpaRepository.class);
    private final ProcessorClusterService service = new ProcessorClusterService(instances, processors, segments,
            claims, Duration.ofSeconds(60), Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void mapsEachSegmentToThePodThatHoldsIt() {
        when(processors.findAllByApplicationAndNameOrderByInstanceIdAsc(APP, NAME))
                .thenReturn(List.of(processor("pod-a", 2, 4), processor("pod-b", 1, 4)));
        when(instances.findAllByOrderByApplicationAscInstanceIdAsc())
                .thenReturn(List.of(instance("pod-a", "1@pod-a"), instance("pod-b", "1@pod-b")));
        when(segments.findAllByApplicationAndProcessorOrderBySegmentIdAsc(APP, NAME)).thenReturn(List.of(
                segment("pod-a", 0, 100L, null, 5L, false), segment("pod-a", 1, 40L, 80L, 40L, true)));
        when(claims.findAllByApplicationAndProcessorOrderBySegmentIdAsc(APP, NAME)).thenReturn(List.of(
                claim(0, "1@pod-a", NOW.minusSeconds(5)),
                claim(1, "1@pod-a", NOW.minusSeconds(5)),
                claim(2, "1@pod-gone", NOW.minusSeconds(300)),
                claim(3, null, NOW.minusSeconds(300))));

        ProcessorClusterService.ProcessorCluster cluster = service.cluster(APP, NAME);

        assertThat(cluster.segments()).extracting(ProcessorClusterService.ClusterSegment::segmentId)
                .containsExactly(0, 1, 2, 3);
        assertThat(cluster.segments()).extracting(ProcessorClusterService.ClusterSegment::claim).containsExactly(
                ProcessorClusterService.ClaimState.CLAIMED, ProcessorClusterService.ClaimState.CLAIMED,
                ProcessorClusterService.ClaimState.STALE, ProcessorClusterService.ClaimState.UNCLAIMED);
        assertThat(cluster.segments().get(0).instanceId()).isEqualTo("pod-a");
        assertThat(cluster.segments().get(2).instanceId()).isNull();
        assertThat(cluster.unclaimed()).isEqualTo(1);
        assertThat(cluster.staleClaims()).isEqualTo(1);
        assertThat(cluster.freeThreads()).isEqualTo(5);
        assertThat(cluster.maxLag()).isEqualTo(40L);
        assertThat(cluster.segments().get(1).replayProgress()).isEqualTo(0.5);
        assertThat(cluster.replay()).isEqualTo(new ProcessorClusterService.Replay(1, 0.5));
    }

    @Test
    void reportsClaimHealthPerProcessor() {
        when(claims.findAll()).thenReturn(List.of(
                claim(0, "1@pod-a", NOW.minusSeconds(5)),
                claim(1, "1@pod-a", NOW.minusSeconds(120)),
                claim(2, null, null)));

        assertThat(service.claimHealth())
                .containsExactly(new ProcessorClusterService.ClaimHealth(APP, NAME, 1, 1));
    }

    @Test
    void unknownProcessorIsNotFound() {
        when(processors.findAllByApplicationAndNameOrderByInstanceIdAsc(APP, NAME)).thenReturn(List.of());

        assertThatThrownBy(() -> service.cluster(APP, NAME)).isInstanceOf(ResponseStatusException.class);
    }

    private static ConsoleProcessorEntity processor(String instanceId, int activeThreads, int capacity) {
        ConsoleProcessorEntity entity = new ConsoleProcessorEntity();
        entity.setApplication(APP);
        entity.setInstanceId(instanceId);
        entity.setName(NAME);
        entity.setRunning(true);
        entity.setSupportsReset(true);
        entity.setActiveThreads(activeThreads);
        entity.setCapacity(capacity);
        return entity;
    }

    private static ConsoleInstanceEntity instance(String instanceId, String owner) {
        ConsoleInstanceEntity entity = new ConsoleInstanceEntity();
        entity.setApplication(APP);
        entity.setInstanceId(instanceId);
        entity.setTokenOwner(owner);
        entity.setLastSeen(NOW);
        return entity;
    }

    private static ConsoleSegmentEntity segment(String instanceId, int segmentId, Long current, Long reset, Long lag,
                                                boolean replaying) {
        ConsoleSegmentEntity entity = new ConsoleSegmentEntity();
        entity.setApplication(APP);
        entity.setInstanceId(instanceId);
        entity.setProcessor(NAME);
        entity.setSegmentId(segmentId);
        entity.setOnePartOf(4);
        entity.setCaughtUp(!replaying);
        entity.setReplaying(replaying);
        entity.setCurrentPosition(current);
        entity.setResetPosition(reset);
        entity.setLag(lag);
        return entity;
    }

    private static ConsoleSegmentClaimEntity claim(int segmentId, String owner, Instant claimedAt) {
        ConsoleSegmentClaimEntity entity = new ConsoleSegmentClaimEntity();
        entity.setApplication(APP);
        entity.setProcessor(NAME);
        entity.setSegmentId(segmentId);
        entity.setOwner(owner);
        entity.setClaimedAt(claimedAt);
        entity.setUpdatedAt(NOW);
        return entity;
    }
}
