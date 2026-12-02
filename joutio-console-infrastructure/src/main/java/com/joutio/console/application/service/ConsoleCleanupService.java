package com.joutio.console.application.service;

import com.joutio.console.infrastructure.out.persistence.entity.ConsoleInstanceEntity;
import com.joutio.console.infrastructure.out.persistence.repository.ConsoleDlqStatJpaRepository;
import com.joutio.console.infrastructure.out.persistence.repository.ConsoleSegmentClaimJpaRepository;
import com.joutio.console.infrastructure.out.persistence.repository.ConsoleInstanceJpaRepository;
import com.joutio.console.infrastructure.out.persistence.repository.ConsoleProcessorJpaRepository;
import com.joutio.console.infrastructure.out.persistence.repository.ConsoleSegmentJpaRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * Purge les instances dont l'agent ne pousse plus (pod remplacé/arrêté) et leurs lignes filles :
 * sans cela, les anciens réplicas resteraient affichés « hors ligne » indéfiniment. DLQ et claims, partagés par les
 * répliques, partent avec la dernière instance de l'application.
 */
@Service
public class ConsoleCleanupService {

    private static final Logger logger = LoggerFactory.getLogger(ConsoleCleanupService.class);
    private static final Duration STALE_AFTER = Duration.ofMinutes(10);
    private static final long INITIAL_DELAY_MS = 60_000;
    private static final long CLEANUP_INTERVAL_MS = 300_000;

    private final ConsoleInstanceJpaRepository instanceRepository;
    private final ConsoleProcessorJpaRepository processorRepository;
    private final ConsoleSegmentJpaRepository segmentRepository;
    private final ConsoleDlqStatJpaRepository dlqStatRepository;
    private final ConsoleSegmentClaimJpaRepository claimRepository;

    public ConsoleCleanupService(ConsoleInstanceJpaRepository instanceRepository,
                                 ConsoleProcessorJpaRepository processorRepository,
                                 ConsoleSegmentJpaRepository segmentRepository,
                                 ConsoleDlqStatJpaRepository dlqStatRepository,
                                 ConsoleSegmentClaimJpaRepository claimRepository) {
        this.instanceRepository = instanceRepository;
        this.processorRepository = processorRepository;
        this.segmentRepository = segmentRepository;
        this.dlqStatRepository = dlqStatRepository;
        this.claimRepository = claimRepository;
    }

    @Scheduled(fixedDelay = CLEANUP_INTERVAL_MS, initialDelay = INITIAL_DELAY_MS)
    @Transactional
    public void purgeStaleInstances() {
        Instant cutoff = Instant.now().minus(STALE_AFTER);
        List<ConsoleInstanceEntity> stale = instanceRepository.findAllByLastSeenBefore(cutoff);
        if (stale.isEmpty()) {
            logger.debug("Console cleanup: no stale instance (cutoff {})", cutoff);
            return;
        }
        for (ConsoleInstanceEntity instance : stale) {
            processorRepository.deleteByApplicationAndInstanceId(instance.getApplication(), instance.getInstanceId());
            segmentRepository.deleteByApplicationAndInstanceId(instance.getApplication(), instance.getInstanceId());
            instanceRepository.delete(instance);
        }
        instanceRepository.flush();
        dlqStatRepository.deleteOrphans();
        claimRepository.deleteOrphans();
        logger.info("Purged {} stale console instance(s) (last seen before {})", stale.size(), cutoff);
    }
}
