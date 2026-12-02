package com.joutio.console.application.service;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.MultiGauge;
import io.micrometer.core.instrument.Tags;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import java.util.List;

/**
 * Santé des claims du token store, par application et processor : {@code joutio.console.segment.claims.stale} (claim
 * non renouvelé, pod figé ou disparu) et {@code joutio.console.segment.claims.unclaimed} (segment sans propriétaire).
 * Alertes : {@code devops/joutio-gitops/monitoring/prometheus-rules.yml}.
 */
@Component
public class ClaimHealthMetrics {

    private final ProcessorClusterService clusterService;
    private final MultiGauge stale;
    private final MultiGauge unclaimed;

    public ClaimHealthMetrics(ProcessorClusterService clusterService, MeterRegistry registry) {
        this.clusterService = clusterService;
        this.stale = MultiGauge.builder("joutio.console.segment.claims.stale")
                .description("Segments dont le claim n'est plus renouvelé")
                .register(registry);
        this.unclaimed = MultiGauge.builder("joutio.console.segment.claims.unclaimed")
                .description("Segments sans propriétaire")
                .register(registry);
    }

    @Scheduled(fixedDelay = 30_000, initialDelay = 30_000)
    public void refresh() {
        List<ProcessorClusterService.ClaimHealth> health = clusterService.claimHealth();
        stale.register(health.stream()
                .map(row -> MultiGauge.Row.of(tags(row), row.staleClaims()))
                .toList(), true);
        unclaimed.register(health.stream()
                .map(row -> MultiGauge.Row.of(tags(row), row.unclaimed()))
                .toList(), true);
    }

    private static Tags tags(ProcessorClusterService.ClaimHealth row) {
        return Tags.of("target_application", row.application(), "processor", row.processor());
    }
}
