package com.joutio.console.infrastructure.in.api;

import com.joutio.console.application.service.AuditService;
import com.joutio.console.application.service.InstanceCalls;
import com.joutio.console.application.service.ProcessorReplayService;
import com.joutio.console.domain.model.AuditAction;
import com.joutio.console.domain.model.AuditEntry;
import com.joutio.console.domain.model.AuditResult;
import com.joutio.console.infrastructure.out.persistence.entity.ConsoleInstanceEntity;
import com.joutio.console.infrastructure.out.persistence.entity.ConsoleProcessorEntity;
import com.joutio.console.infrastructure.out.persistence.entity.ConsoleSegmentClaimEntity;
import com.joutio.console.infrastructure.out.persistence.repository.ConsoleInstanceJpaRepository;
import com.joutio.console.infrastructure.out.persistence.repository.ConsoleProcessorJpaRepository;
import com.joutio.console.infrastructure.out.persistence.repository.ConsoleSegmentClaimJpaRepository;
import com.joutio.microservice.security.SecurityHelper;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.UriComponentsBuilder;
import org.springframework.web.util.UriUtils;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * Actions d'exploitation (proxy M2M vers l'API interne du service ciblé) — réservées aux
 * administrateurs et <b>toutes auditées</b>.
 *
 * <p>Les actions sur un processor visent un pod (adresse donnée par l'agent, repli sur l'URL du Service) ; le replay
 * et les actions « toutes instances » itèrent les pods qui hébergent le processor. La DLQ, table partagée par les
 * répliques, se traite sur n'importe lequel.</p>
 */
@RestController
@RequestMapping("/api/console/actions")
@PreAuthorize("hasRole('ADMIN')")
public class ConsoleActionController {

    private static final String JSON = "{";

    private final InstanceCalls calls;
    private final AuditService auditService;
    private final ProcessorReplayService replayService;
    private final ConsoleInstanceJpaRepository instanceRepository;
    private final ConsoleProcessorJpaRepository processorRepository;
    private final ConsoleSegmentClaimJpaRepository claimRepository;

    public ConsoleActionController(InstanceCalls calls,
                                   AuditService auditService,
                                   ProcessorReplayService replayService,
                                   ConsoleInstanceJpaRepository instanceRepository,
                                   ConsoleProcessorJpaRepository processorRepository,
                                   ConsoleSegmentClaimJpaRepository claimRepository) {
        this.calls = calls;
        this.auditService = auditService;
        this.replayService = replayService;
        this.instanceRepository = instanceRepository;
        this.processorRepository = processorRepository;
        this.claimRepository = claimRepository;
    }

    // ------------------------------------------------------------------ DLQ (par application et processor)

    @PostMapping("/dlq/{application}/{processor}/sequences/{sequenceId}/retry")
    public ResponseEntity<String> retryDlqSequence(@PathVariable String application,
                                                   @PathVariable String processor,
                                                   @PathVariable String sequenceId) {
        String path = "/dlq/" + segment(processor) + "/sequences/" + segment(sequenceId) + "/retry";
        return execute(AuditAction.RETRY_DLQ_SEQUENCE, application, null,
                processor + "#" + sequenceId, null, () -> calls.postAny(application, path));
    }

    /** Rejoue toutes les séquences, ou celles retenues par les filtres (cause, ancienneté, nombre d'essais). */
    @PostMapping("/dlq/{application}/{processor}/retry")
    public ResponseEntity<String> retryDlq(@PathVariable String application,
                                           @PathVariable String processor,
                                           @RequestParam(required = false) String cause,
                                           @RequestParam(required = false) Instant enqueuedBefore,
                                           @RequestParam(required = false) Integer minAttempts) {
        String path = UriComponentsBuilder.fromPath("/dlq/" + segment(processor) + "/retry")
                .queryParamIfPresent("cause", java.util.Optional.ofNullable(cause).filter(value -> !value.isBlank()))
                .queryParamIfPresent("enqueuedBefore", java.util.Optional.ofNullable(enqueuedBefore))
                .queryParamIfPresent("minAttempts", java.util.Optional.ofNullable(minAttempts))
                .build()
                .toUriString();
        String parameters = "cause=" + cause + ", enqueuedBefore=" + enqueuedBefore + ", minAttempts=" + minAttempts;
        return execute(AuditAction.RETRY_DLQ, application, null, processor, parameters,
                () -> calls.postAny(application, path));
    }

    @DeleteMapping("/dlq/{application}/{processor}/sequences/{sequenceId}")
    public ResponseEntity<String> deleteDlqSequence(@PathVariable String application,
                                                    @PathVariable String processor,
                                                    @PathVariable String sequenceId) {
        String path = "/dlq/" + segment(processor) + "/sequences/" + segment(sequenceId);
        return execute(AuditAction.DELETE_DLQ_SEQUENCE, application, null,
                processor + "#" + sequenceId, null, () -> calls.deleteAny(application, path));
    }

    @PostMapping("/dlq/{application}/{processor}/clear")
    public ResponseEntity<String> clearDlq(@PathVariable String application, @PathVariable String processor) {
        String path = "/dlq/" + segment(processor) + "/clear";
        return execute(AuditAction.CLEAR_DLQ, application, null, processor, null,
                () -> calls.postAny(application, path));
    }

    // ------------------------------------------------------------------ processors (par instance)

    @PostMapping("/processors/{application}/{instanceId}/{name}/pause")
    public ResponseEntity<String> pauseProcessor(@PathVariable String application,
                                                 @PathVariable String instanceId,
                                                 @PathVariable String name) {
        String path = "/processors/" + segment(name) + "/pause";
        return execute(AuditAction.PAUSE_PROCESSOR, application, instanceId, name, null,
                () -> calls.post(application, instanceId, path));
    }

    @PostMapping("/processors/{application}/{instanceId}/{name}/start")
    public ResponseEntity<String> startProcessor(@PathVariable String application,
                                                 @PathVariable String instanceId,
                                                 @PathVariable String name) {
        String path = "/processors/" + segment(name) + "/start";
        return execute(AuditAction.START_PROCESSOR, application, instanceId, name, null,
                () -> calls.post(application, instanceId, path));
    }

    @PostMapping("/processors/{application}/{instanceId}/{name}/segments/{segmentId}/split")
    public ResponseEntity<String> splitSegment(@PathVariable String application,
                                               @PathVariable String instanceId,
                                               @PathVariable String name,
                                               @PathVariable int segmentId) {
        String path = "/processors/" + segment(name) + "/segments/" + segmentId + "/split";
        return execute(AuditAction.SPLIT_SEGMENT, application, instanceId,
                name + "#" + segmentId, null, () -> calls.post(application, instanceId, path));
    }

    @PostMapping("/processors/{application}/{instanceId}/{name}/segments/{segmentId}/merge")
    public ResponseEntity<String> mergeSegment(@PathVariable String application,
                                               @PathVariable String instanceId,
                                               @PathVariable String name,
                                               @PathVariable int segmentId) {
        String path = "/processors/" + segment(name) + "/segments/" + segmentId + "/merge";
        return execute(AuditAction.MERGE_SEGMENT, application, instanceId,
                name + "#" + segmentId, null, () -> calls.post(application, instanceId, path));
    }

    // ------------------------------------------------------------------ processors (cluster)

    /** Pause, reset et redémarrage sur toutes les répliques : une seule action, une seule ligne d'audit. */
    @PostMapping("/processors/{application}/{name}/replay")
    public ProcessorReplayService.ReplayResult replay(@PathVariable String application,
                                                      @PathVariable String name,
                                                      @RequestBody ProcessorReplayService.ResetRequest request) {
        String position = request.position() == null ? "TAIL" : request.position();
        return replayService.replay(application, name,
                new ProcessorReplayService.ResetRequest(position, request.instant()), SecurityHelper.getUserEmail());
    }

    /** Libère un segment sur le pod qui le tient d'après le token store ; une autre réplique le reprend. */
    @PostMapping("/processors/{application}/{name}/segments/{segmentId}/release")
    public ResponseEntity<String> releaseSegment(@PathVariable String application,
                                                 @PathVariable String name,
                                                 @PathVariable int segmentId) {
        String instanceId = ownerInstance(application, name, segmentId);
        String path = "/processors/" + segment(name) + "/segments/" + segmentId + "/release";
        return execute(AuditAction.RELEASE_SEGMENT, application, instanceId, name + "#" + segmentId, null,
                () -> calls.post(application, instanceId, path));
    }

    @PostMapping("/processors/{application}/{name}/pause-all")
    public AllInstancesResponse pauseAll(@PathVariable String application, @PathVariable String name) {
        return executeAll(AuditAction.PAUSE_PROCESSOR, application, name, "pause");
    }

    @PostMapping("/processors/{application}/{name}/start-all")
    public AllInstancesResponse startAll(@PathVariable String application, @PathVariable String name) {
        return executeAll(AuditAction.START_PROCESSOR, application, name, "start");
    }

    // ------------------------------------------------------------------ scheduled events

    @DeleteMapping("/scheduled-events/{application}/{taskName}/{taskInstance}")
    public ResponseEntity<String> cancelScheduledEvent(@PathVariable String application,
                                                       @PathVariable String taskName,
                                                       @PathVariable String taskInstance) {
        String path = "/scheduled-events/" + segment(taskName) + "/" + segment(taskInstance);
        return execute(AuditAction.CANCEL_SCHEDULED_EVENT, application, null,
                taskName + "#" + taskInstance, null, () -> calls.deleteAny(application, path));
    }

    // ------------------------------------------------------------------ helpers

    private String ownerInstance(String application, String name, int segmentId) {
        String owner = claimRepository.findAllByApplicationAndProcessorOrderBySegmentIdAsc(application, name).stream()
                .filter(claim -> claim.getSegmentId() == segmentId)
                .map(ConsoleSegmentClaimEntity::getOwner)
                .findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Unknown segment: " + name + "#" + segmentId));
        if (owner == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Segment is not claimed: " + name + "#" + segmentId);
        }
        return instanceRepository.findAllByOrderByApplicationAscInstanceIdAsc().stream()
                .filter(instance -> instance.getApplication().equals(application) && owner.equals(instance.getTokenOwner()))
                .map(ConsoleInstanceEntity::getInstanceId)
                .findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT,
                        "Segment owner is not a known instance: " + owner));
    }

    private AllInstancesResponse executeAll(AuditAction action, String application, String name, String operation) {
        List<String> instanceIds = processorRepository.findAllByApplicationAndNameOrderByInstanceIdAsc(application, name)
                .stream()
                .map(ConsoleProcessorEntity::getInstanceId)
                .toList();
        List<String> failures = new ArrayList<>();
        int succeeded = 0;
        String path = "/processors/" + segment(name) + "/" + operation;
        for (String instanceId : instanceIds) {
            try {
                calls.post(application, instanceId, path);
                succeeded++;
            } catch (RuntimeException exception) {
                failures.add(instanceId + ": " + exception.getMessage());
            }
        }
        auditService.record(new AuditEntry(Instant.now(), SecurityHelper.getUserEmail(), action,
                application, null, name + "#all", "instances=" + instanceIds.size(),
                failures.isEmpty() ? AuditResult.SUCCESS : AuditResult.FAILURE,
                failures.isEmpty() ? null : truncate(String.join("; ", failures))));
        return new AllInstancesResponse(instanceIds.size(), succeeded, failures);
    }

    private ResponseEntity<String> execute(AuditAction action, String application, String instanceId,
                                           String target, String parameters, Supplier<String> call) {
        try {
            String body = call.get();
            audit(action, application, instanceId, target, parameters, AuditResult.SUCCESS, null);
            return ResponseEntity.ok()
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body == null || body.isBlank() ? JSON + "}" : body);
        } catch (RuntimeException exception) {
            audit(action, application, instanceId, target, parameters, AuditResult.FAILURE,
                    truncate(exception.getMessage()));
            throw exception;
        }
    }

    private void audit(AuditAction action, String application, String instanceId, String target,
                       String parameters, AuditResult result, String error) {
        auditService.record(new AuditEntry(Instant.now(), SecurityHelper.getUserEmail(), action,
                application, instanceId, target, parameters, result, error));
    }

    private static String segment(String value) {
        return UriUtils.encodePathSegment(value, StandardCharsets.UTF_8);
    }

    private static String truncate(String value) {
        if (value == null || value.length() <= 1024) {
            return value;
        }
        return value.substring(0, 1024) + "…";
    }

    // ------------------------------------------------------------------ contracts

    public record AllInstancesResponse(int instances, int succeeded, List<String> failures) {
    }
}
