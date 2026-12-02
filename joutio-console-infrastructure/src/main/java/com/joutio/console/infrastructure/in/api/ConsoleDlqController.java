package com.joutio.console.infrastructure.in.api;

import com.joutio.console.application.service.InstanceCalls;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.UriComponentsBuilder;
import org.springframework.web.util.UriUtils;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Optional;

/**
 * Lecture des séquences DLQ d'un processor : la file est une table partagée par les répliques, lue sur n'importe
 * laquelle ({@code /internal/console/dlq/{group}}). Filtres : cause (type ou message), ancienneté, nombre d'essais.
 */
@RestController
@RequestMapping("/api/console/dlq")
@PreAuthorize("hasRole('ADMIN')")
public class ConsoleDlqController {

    private static final int MAX_PAGE_SIZE = 100;

    private final InstanceCalls calls;

    public ConsoleDlqController(InstanceCalls calls) {
        this.calls = calls;
    }

    @GetMapping("/{application}/{processor}/sequences")
    public ResponseEntity<String> sequences(@PathVariable String application,
                                            @PathVariable String processor,
                                            @RequestParam(defaultValue = "0") int page,
                                            @RequestParam(defaultValue = "20") int size,
                                            @RequestParam(required = false) String cause,
                                            @RequestParam(required = false) Instant enqueuedBefore,
                                            @RequestParam(required = false) Integer minAttempts) {
        String path = UriComponentsBuilder
                .fromPath("/dlq/" + UriUtils.encodePathSegment(processor, StandardCharsets.UTF_8))
                .queryParam("page", Math.max(0, page))
                .queryParam("size", Math.max(1, Math.min(size, MAX_PAGE_SIZE)))
                .queryParamIfPresent("cause", Optional.ofNullable(cause).filter(value -> !value.isBlank()))
                .queryParamIfPresent("enqueuedBefore", Optional.ofNullable(enqueuedBefore))
                .queryParamIfPresent("minAttempts", Optional.ofNullable(minAttempts))
                .build()
                .toUriString();
        String body = calls.getAny(application, path);
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_JSON)
                .body(body == null || body.isBlank() ? "{}" : body);
    }
}
