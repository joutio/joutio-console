package com.joutio.console.application.service;

import com.joutio.console.infrastructure.out.persistence.entity.ConsoleInstanceEntity;
import com.joutio.console.infrastructure.out.persistence.entity.ConsoleProcessorEntity;
import com.joutio.console.infrastructure.out.persistence.entity.ConsoleSegmentClaimEntity;
import com.joutio.console.infrastructure.out.persistence.entity.ConsoleSegmentEntity;
import com.joutio.console.infrastructure.out.persistence.repository.ConsoleInstanceJpaRepository;
import com.joutio.console.infrastructure.out.persistence.repository.ConsoleProcessorJpaRepository;
import com.joutio.console.infrastructure.out.persistence.repository.ConsoleSegmentClaimJpaRepository;
import com.joutio.console.infrastructure.out.persistence.repository.ConsoleSegmentJpaRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Un processor vu sur toutes les répliques de son application (contenu natif de l'AxonIQ Platform) : quel pod tient
 * chaque segment d'après le token store, segments libres, claims figés, capacité libre, lag et progression d'un
 * replay.
 */
@Service
public class ProcessorClusterService {

    private final ConsoleInstanceJpaRepository instanceRepository;
    private final ConsoleProcessorJpaRepository processorRepository;
    private final ConsoleSegmentJpaRepository segmentRepository;
    private final ConsoleSegmentClaimJpaRepository claimRepository;
    private final Duration staleAfter;
    private final Clock clock;

    @Autowired
    public ProcessorClusterService(ConsoleInstanceJpaRepository instanceRepository,
                                   ConsoleProcessorJpaRepository processorRepository,
                                   ConsoleSegmentJpaRepository segmentRepository,
                                   ConsoleSegmentClaimJpaRepository claimRepository,
                                   @Value("${joutio.console.claims.stale-after:60s}") Duration staleAfter) {
        this(instanceRepository, processorRepository, segmentRepository, claimRepository, staleAfter,
                Clock.systemUTC());
    }

    ProcessorClusterService(ConsoleInstanceJpaRepository instanceRepository,
                            ConsoleProcessorJpaRepository processorRepository,
                            ConsoleSegmentJpaRepository segmentRepository,
                            ConsoleSegmentClaimJpaRepository claimRepository,
                            Duration staleAfter,
                            Clock clock) {
        this.instanceRepository = instanceRepository;
        this.processorRepository = processorRepository;
        this.segmentRepository = segmentRepository;
        this.claimRepository = claimRepository;
        this.staleAfter = staleAfter;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public ProcessorCluster cluster(String application, String name) {
        List<ConsoleProcessorEntity> processors =
                processorRepository.findAllByApplicationAndNameOrderByInstanceIdAsc(application, name);
        if (processors.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown processor: " + application + "/" + name);
        }
        Map<String, ConsoleInstanceEntity> instances = instanceRepository.findAllByOrderByApplicationAscInstanceIdAsc()
                .stream()
                .filter(instance -> instance.getApplication().equals(application))
                .collect(Collectors.toMap(ConsoleInstanceEntity::getInstanceId, Function.identity()));
        Map<String, String> instanceByOwner = instances.values().stream()
                .filter(instance -> instance.getTokenOwner() != null)
                .collect(Collectors.toMap(ConsoleInstanceEntity::getTokenOwner, ConsoleInstanceEntity::getInstanceId,
                        (first, second) -> first));
        Map<Integer, ConsoleSegmentEntity> processed = segmentRepository
                .findAllByApplicationAndProcessorOrderBySegmentIdAsc(application, name)
                .stream()
                .collect(Collectors.toMap(ConsoleSegmentEntity::getSegmentId, Function.identity(),
                        (first, second) -> first, TreeMap::new));
        Map<Integer, ConsoleSegmentClaimEntity> claims = claimRepository
                .findAllByApplicationAndProcessorOrderBySegmentIdAsc(application, name)
                .stream()
                .collect(Collectors.toMap(ConsoleSegmentClaimEntity::getSegmentId, Function.identity(),
                        (first, second) -> first, TreeMap::new));

        Instant now = clock.instant();
        TreeMap<Integer, ClusterSegment> segments = new TreeMap<>();
        claims.values().forEach(claim -> segments.put(claim.getSegmentId(),
                segment(claim, processed.get(claim.getSegmentId()), instanceByOwner, now)));
        processed.values().stream()
                .filter(segment -> !segments.containsKey(segment.getSegmentId()))
                .forEach(segment -> segments.put(segment.getSegmentId(), segment(null, segment, instanceByOwner, now)));

        List<ClusterInstance> clusterInstances = processors.stream()
                .map(processor -> instance(processor, instances.get(processor.getInstanceId())))
                .toList();
        List<ClusterSegment> segmentList = List.copyOf(segments.values());
        return new ProcessorCluster(application, name,
                processors.stream().anyMatch(ConsoleProcessorEntity::isSupportsReset),
                clusterInstances, segmentList,
                segmentList.stream().filter(segment -> segment.claim() == ClaimState.UNCLAIMED).count(),
                segmentList.stream().filter(segment -> segment.claim() == ClaimState.STALE).count(),
                clusterInstances.stream().mapToInt(instance -> Math.max(0, instance.capacity() - instance.activeThreads()))
                        .sum(),
                segmentList.stream().map(ClusterSegment::lag).filter(Objects::nonNull).max(Long::compareTo)
                        .orElse(null),
                replay(segmentList));
    }

    /** Claims figés et segments libres, par application et processor : jauges de la console. */
    @Transactional(readOnly = true)
    public List<ClaimHealth> claimHealth() {
        Instant now = clock.instant();
        return claimRepository.findAll().stream()
                .collect(Collectors.groupingBy(claim -> List.of(claim.getApplication(), claim.getProcessor())))
                .entrySet()
                .stream()
                .map(entry -> new ClaimHealth(entry.getKey().get(0), entry.getKey().get(1),
                        entry.getValue().stream().filter(claim -> state(claim, now) == ClaimState.STALE).count(),
                        entry.getValue().stream().filter(claim -> state(claim, now) == ClaimState.UNCLAIMED).count()))
                .sorted(Comparator.comparing(ClaimHealth::application).thenComparing(ClaimHealth::processor))
                .toList();
    }

    private ClusterSegment segment(ConsoleSegmentClaimEntity claim, ConsoleSegmentEntity segment,
                                   Map<String, String> instanceByOwner, Instant now) {
        String owner = claim == null ? null : claim.getOwner();
        String instanceId = segment != null ? segment.getInstanceId() : instanceByOwner.get(owner);
        Long current = segment == null ? null : segment.getCurrentPosition();
        Long reset = segment == null ? null : segment.getResetPosition();
        boolean replaying = segment != null && segment.isReplaying();
        return new ClusterSegment(
                claim != null ? claim.getSegmentId() : segment.getSegmentId(),
                segment == null ? null : segment.getOnePartOf(),
                owner,
                instanceId,
                claim == null ? null : claim.getClaimedAt(),
                claim == null ? ClaimState.CLAIMED : state(claim, now),
                segment == null ? null : segment.isCaughtUp(),
                replaying,
                segment != null && segment.isErrorState(),
                segment == null ? null : segment.getErrorType(),
                segment == null ? null : segment.getErrorMessage(),
                current,
                reset,
                segment == null ? null : segment.getLag(),
                replaying ? progress(current, reset) : null);
    }

    private ClaimState state(ConsoleSegmentClaimEntity claim, Instant now) {
        if (claim.getOwner() == null) {
            return ClaimState.UNCLAIMED;
        }
        if (claim.getClaimedAt() == null || claim.getClaimedAt().plus(staleAfter).isBefore(now)) {
            return ClaimState.STALE;
        }
        return ClaimState.CLAIMED;
    }

    private static ClusterInstance instance(ConsoleProcessorEntity processor, ConsoleInstanceEntity instance) {
        return new ClusterInstance(processor.getInstanceId(),
                instance == null ? null : instance.getTokenOwner(),
                instance == null ? null : instance.getLastSeen(),
                processor.isRunning(), processor.isError(), processor.isReplaying(),
                processor.getActiveThreads(), processor.getCapacity());
    }

    private static Replay replay(List<ClusterSegment> segments) {
        List<ClusterSegment> replaying = segments.stream().filter(ClusterSegment::replaying).toList();
        if (replaying.isEmpty()) {
            return null;
        }
        long current = replaying.stream().map(ClusterSegment::currentPosition).filter(Objects::nonNull)
                .mapToLong(Long::longValue).sum();
        long reset = replaying.stream().map(ClusterSegment::resetPosition).filter(Objects::nonNull)
                .mapToLong(Long::longValue).sum();
        return new Replay(replaying.size(), progress(current, reset));
    }

    static Double progress(Long current, Long reset) {
        if (current == null || reset == null || reset <= 0) {
            return null;
        }
        return Math.min(1.0, (double) current / reset);
    }

    // ------------------------------------------------------------------ contracts

    public enum ClaimState { CLAIMED, UNCLAIMED, STALE }

    /**
     * {@code unclaimed} : segments sans propriétaire ; {@code staleClaims} : claims non renouvelés depuis
     * {@code joutio.console.claims.stale-after} ; {@code freeThreads} : threads libres sur toutes les répliques.
     */
    public record ProcessorCluster(String application, String name, boolean supportsReset,
                                   List<ClusterInstance> instances, List<ClusterSegment> segments,
                                   long unclaimed, long staleClaims, int freeThreads, Long maxLag, Replay replay) {
    }

    public record ClusterInstance(String instanceId, String tokenOwner, Instant lastSeen, boolean running,
                                  boolean error, boolean replaying, int activeThreads, int capacity) {
    }

    /** {@code onePartOf}, {@code caughtUp} et les positions viennent du pod qui traite le segment. */
    public record ClusterSegment(int segmentId, Integer onePartOf, String owner, String instanceId, Instant claimedAt,
                                 ClaimState claim, Boolean caughtUp, boolean replaying, boolean errorState,
                                 String errorType, String errorMessage, Long currentPosition, Long resetPosition,
                                 Long lag, Double replayProgress) {
    }

    public record Replay(int segments, Double progress) {
    }

    public record ClaimHealth(String application, String processor, long staleClaims, long unclaimed) {
    }
}
