package com.joutio.console.application.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.joutio.console.domain.model.AuditAction;
import com.joutio.console.domain.model.AuditEntry;
import com.joutio.console.domain.model.AuditResult;
import com.joutio.console.infrastructure.out.persistence.entity.ConsoleProcessorEntity;
import com.joutio.console.infrastructure.out.persistence.repository.ConsoleProcessorJpaRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.UriUtils;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Replay d'un processor sur toutes ses répliques, en un geste : pause partout, attente de l'arrêt effectif, reset
 * des tokens par une seule réplique (le token store est partagé), redémarrage partout. Une seule ligne d'audit ; les
 * répliques redémarrent même si le reset échoue, sur leurs anciens tokens.
 */
@Service
public class ProcessorReplayService {

    private static final Logger logger = LoggerFactory.getLogger(ProcessorReplayService.class);

    private final InstanceCalls calls;
    private final ConsoleProcessorJpaRepository processorRepository;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;
    private final Duration stopTimeout;
    private final Duration pollInterval;

    @Autowired
    public ProcessorReplayService(InstanceCalls calls,
                                  ConsoleProcessorJpaRepository processorRepository,
                                  AuditService auditService,
                                  ObjectMapper objectMapper) {
        this(calls, processorRepository, auditService, objectMapper, Duration.ofSeconds(30), Duration.ofMillis(500));
    }

    ProcessorReplayService(InstanceCalls calls,
                           ConsoleProcessorJpaRepository processorRepository,
                           AuditService auditService,
                           ObjectMapper objectMapper,
                           Duration stopTimeout,
                           Duration pollInterval) {
        this.calls = calls;
        this.processorRepository = processorRepository;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
        this.stopTimeout = stopTimeout;
        this.pollInterval = pollInterval;
    }

    public ReplayResult replay(String application, String name, ResetRequest request, String actor) {
        List<String> instanceIds = processorRepository.findAllByApplicationAndNameOrderByInstanceIdAsc(application, name)
                .stream()
                .map(ConsoleProcessorEntity::getInstanceId)
                .toList();
        if (instanceIds.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown processor: " + application + "/" + name);
        }
        String processorPath = "/processors/" + UriUtils.encodePathSegment(name, StandardCharsets.UTF_8);
        String parameters = request.position() + (request.instant() == null ? "" : "@" + request.instant())
                + ", instances=" + instanceIds.size();
        List<String> startFailures = new ArrayList<>();
        try {
            for (String instanceId : instanceIds) {
                calls.post(application, instanceId, processorPath + "/pause");
            }
            awaitStopped(application, instanceIds, processorPath);
            calls.post(application, instanceIds.getFirst(), processorPath + "/reset", request);
        } catch (RuntimeException exception) {
            startAll(application, instanceIds, processorPath, startFailures);
            audit(actor, application, name, parameters, AuditResult.FAILURE, exception.getMessage());
            throw exception;
        }
        startAll(application, instanceIds, processorPath, startFailures);
        audit(actor, application, name, parameters,
                startFailures.isEmpty() ? AuditResult.SUCCESS : AuditResult.FAILURE,
                startFailures.isEmpty() ? null : "start: " + String.join("; ", startFailures));
        return new ReplayResult(instanceIds.size(), request.position(), request.instant(), startFailures);
    }

    private void awaitStopped(String application, List<String> instanceIds, String processorPath) {
        Instant deadline = Instant.now().plus(stopTimeout);
        List<String> running = new ArrayList<>(instanceIds);
        while (true) {
            running.removeIf(instanceId -> !running(application, instanceId, processorPath));
            if (running.isEmpty()) {
                return;
            }
            if (Instant.now().isAfter(deadline)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "Processor still running after pause on: " + String.join(", ", running));
            }
            sleep();
        }
    }

    private boolean running(String application, String instanceId, String processorPath) {
        try {
            JsonNode processor = objectMapper.readTree(calls.get(application, instanceId, processorPath));
            return processor.path("running").asBoolean(true);
        } catch (com.fasterxml.jackson.core.JsonProcessingException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Unreadable processor state: " + instanceId);
        }
    }

    private void startAll(String application, List<String> instanceIds, String processorPath, List<String> failures) {
        for (String instanceId : instanceIds) {
            try {
                calls.post(application, instanceId, processorPath + "/start");
            } catch (RuntimeException exception) {
                logger.warn("Replay: start failed on {}/{}: {}", application, instanceId, exception.getMessage());
                failures.add(instanceId + ": " + exception.getMessage());
            }
        }
    }

    private void sleep() {
        try {
            Thread.sleep(pollInterval.toMillis());
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Interrupted while waiting for pause");
        }
    }

    private void audit(String actor, String application, String name, String parameters, AuditResult result,
                       String error) {
        auditService.record(new AuditEntry(Instant.now(), actor, AuditAction.REPLAY_PROCESSOR, application, null,
                name + "#all", parameters, result, truncate(error)));
    }

    private static String truncate(String value) {
        return value == null || value.length() <= 1024 ? value : value.substring(0, 1024) + "…";
    }

    public record ResetRequest(String position, Instant instant) {
    }

    /** {@code startFailures} : répliques restées à l'arrêt (à redémarrer à la main). */
    public record ReplayResult(int instances, String position, Instant instant, List<String> startFailures) {
    }
}
