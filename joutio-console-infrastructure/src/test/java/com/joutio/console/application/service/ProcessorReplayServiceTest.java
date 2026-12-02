package com.joutio.console.application.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.joutio.console.domain.model.AuditAction;
import com.joutio.console.domain.model.AuditEntry;
import com.joutio.console.domain.model.AuditResult;
import com.joutio.console.infrastructure.out.persistence.entity.ConsoleProcessorEntity;
import com.joutio.console.infrastructure.out.persistence.repository.ConsoleProcessorJpaRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import java.time.Duration;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ProcessorReplayServiceTest {

    private static final String APP = "joutio-game";
    private static final String PATH = "/processors/game-projection";

    private final InstanceCalls calls = mock(InstanceCalls.class);
    private final ConsoleProcessorJpaRepository processors = mock(ConsoleProcessorJpaRepository.class);
    private final AuditService audit = mock(AuditService.class);
    private final ProcessorReplayService service = new ProcessorReplayService(calls, processors, audit,
            new ObjectMapper(), Duration.ofMillis(200), Duration.ofMillis(10));
    private final ProcessorReplayService.ResetRequest request = new ProcessorReplayService.ResetRequest("TAIL", null);

    @Test
    void pausesEverywhereResetsOnceAndRestartsEverywhere() {
        when(processors.findAllByApplicationAndNameOrderByInstanceIdAsc(APP, "game-projection"))
                .thenReturn(List.of(processor("pod-a"), processor("pod-b")));
        when(calls.get(APP, "pod-a", PATH)).thenReturn("{\"running\":true}", "{\"running\":false}");
        when(calls.get(APP, "pod-b", PATH)).thenReturn("{\"running\":false}");

        ProcessorReplayService.ReplayResult result = service.replay(APP, "game-projection", request, "admin@joutio");

        InOrder order = inOrder(calls);
        order.verify(calls).post(APP, "pod-a", PATH + "/pause");
        order.verify(calls).post(APP, "pod-b", PATH + "/pause");
        order.verify(calls).post(APP, "pod-a", PATH + "/reset", request);
        order.verify(calls).post(APP, "pod-a", PATH + "/start");
        order.verify(calls).post(APP, "pod-b", PATH + "/start");
        verify(calls, never()).post(eq(APP), eq("pod-b"), eq(PATH + "/reset"), any());
        assertThat(result.instances()).isEqualTo(2);
        assertThat(result.startFailures()).isEmpty();
        AuditEntry entry = auditEntry();
        assertThat(entry.action()).isEqualTo(AuditAction.REPLAY_PROCESSOR);
        assertThat(entry.result()).isEqualTo(AuditResult.SUCCESS);
    }

    @Test
    void restartsAndAuditsTheFailureWhenTheResetFails() {
        when(processors.findAllByApplicationAndNameOrderByInstanceIdAsc(APP, "game-projection"))
                .thenReturn(List.of(processor("pod-a")));
        when(calls.get(APP, "pod-a", PATH)).thenReturn("{\"running\":false}");
        when(calls.post(APP, "pod-a", PATH + "/reset", request))
                .thenThrow(new ResponseStatusException(HttpStatus.CONFLICT, "busy"));

        assertThatThrownBy(() -> service.replay(APP, "game-projection", request, "admin@joutio"))
                .isInstanceOf(ResponseStatusException.class);

        verify(calls).post(APP, "pod-a", PATH + "/start");
        assertThat(auditEntry().result()).isEqualTo(AuditResult.FAILURE);
    }

    @Test
    void givesUpWhenAPodDoesNotStop() {
        when(processors.findAllByApplicationAndNameOrderByInstanceIdAsc(APP, "game-projection"))
                .thenReturn(List.of(processor("pod-a")));
        when(calls.get(APP, "pod-a", PATH)).thenReturn("{\"running\":true}");

        assertThatThrownBy(() -> service.replay(APP, "game-projection", request, "admin@joutio"))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("pod-a");

        verify(calls, never()).post(eq(APP), eq("pod-a"), eq(PATH + "/reset"), any());
        verify(calls).post(APP, "pod-a", PATH + "/start");
    }

    private AuditEntry auditEntry() {
        ArgumentCaptor<AuditEntry> captor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(audit).record(captor.capture());
        return captor.getValue();
    }

    private static ConsoleProcessorEntity processor(String instanceId) {
        ConsoleProcessorEntity entity = new ConsoleProcessorEntity();
        entity.setApplication(APP);
        entity.setInstanceId(instanceId);
        entity.setName("game-projection");
        return entity;
    }
}
