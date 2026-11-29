package com.dotran.oms.order.application.service.order;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.OrderId;
import com.dotran.oms.order.application.config.AcceptanceProperties;
import com.dotran.oms.order.application.metrics.SagaMetrics;
import com.dotran.oms.order.application.metrics.SagaMetrics.FailureKind;
import com.dotran.oms.order.application.usecase.order.RejectOverdueOrdersUseCase.RunResult;
import com.dotran.oms.order.support.MutableClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;

import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("RejectOverdueOrdersService")
class RejectOverdueOrdersServiceTest {

    private static final String JOB = "accept-deadline";

    private final OrderDecisionTransactions tx = mock(OrderDecisionTransactions.class);
    private final SagaMetrics metrics = mock(SagaMetrics.class);
    private final MutableClock clock = new MutableClock(Instant.parse("2026-11-26T10:00:00Z"));
    private final RejectOverdueOrdersService service = new RejectOverdueOrdersService(tx,
            AcceptanceProperties.defaults(), metrics, clock);

    @BeforeEach
    void setUp() {
        when(tx.earliestAcceptDue()).thenReturn(Optional.empty());
    }

    @SuppressWarnings("unchecked")
    private List<Set<UUID>> excludedPerCall(int calls) {
        ArgumentCaptor<Set<UUID>> sets = ArgumentCaptor.forClass(Set.class);
        verify(tx, times(calls)).rejectOneOverdue(sets.capture());
        return sets.getAllValues();
    }

    private static OverdueRejectFailure failure(UUID id, Throwable cause) {
        return new OverdueRejectFailure(OrderId.of(id), MerchantId.of(UUID.randomUUID()), cause);
    }

    @Test
    @DisplayName("no startup grace: the first run works; stops when none is due; clean resets the abort gauge")
    void runsUntilNoneDue() {
        when(tx.rejectOneOverdue(any())).thenReturn(true, true, false);
        assertThat(service.run()).isEqualTo(RunResult.CLEAN);
        verify(tx, times(3)).rejectOneOverdue(any());
        verify(metrics).jobRunClean(JOB);
    }

    @Test
    @DisplayName("the gauge gets the earliest deadline (null when nothing waits), read before any reject")
    void gauge() {
        Instant due = clock.instant().minusSeconds(30);
        when(tx.earliestAcceptDue()).thenReturn(Optional.of(due), Optional.empty());
        when(tx.rejectOneOverdue(any())).thenReturn(false);
        service.run();
        service.run();
        verify(metrics).earliestAcceptDue(due);
        verify(metrics).earliestAcceptDue(null);
    }

    @Test
    @DisplayName("kill switch: the gauge is still refreshed, nothing is rejected, the abort gauge untouched")
    void disabled() {
        Instant due = clock.instant().minusSeconds(120);
        when(tx.earliestAcceptDue()).thenReturn(Optional.of(due));
        RejectOverdueOrdersService off = new RejectOverdueOrdersService(tx, new AcceptanceProperties(null,
                new AcceptanceProperties.Job(null, false, null, null)), metrics, clock);
        assertThat(off.run()).isEqualTo(RunResult.DISABLED);
        verify(metrics).earliestAcceptDue(due);
        verify(tx, never()).rejectOneOverdue(any());
        verify(metrics, never()).jobRunClean(any());
        verify(metrics, never()).jobAborted(any());
    }

    @Test
    @DisplayName("at most 50 orders per run")
    void batchSize() {
        when(tx.rejectOneOverdue(any())).thenReturn(true);
        assertThat(service.run()).isEqualTo(RunResult.CLEAN);
        verify(tx, times(50)).rejectOneOverdue(any());
    }

    @Test
    @DisplayName("budget: no new order once 5 s have passed in the run")
    void budget() {
        when(tx.rejectOneOverdue(any())).thenAnswer(i -> {
            clock.advance(Duration.ofSeconds(2));
            return true;
        });
        assertThat(service.run()).isEqualTo(RunResult.CLEAN);
        verify(tx, times(3)).rejectOneOverdue(any()); // starts at 0, 2 and 4 s; not at 6 s
    }

    @Test
    @DisplayName("a failing order: counted with its kind, excluded for the rest of the run, not deferred; the run goes on")
    void rowFailure() {
        UUID bad = UUID.randomUUID();
        when(tx.rejectOneOverdue(any()))
                .thenThrow(failure(bad, new DataIntegrityViolationException("x")))
                .thenThrow(failure(UUID.randomUUID(), new SQLException("lock", "55P03")))
                .thenReturn(true, false);
        assertThat(service.run()).isEqualTo(RunResult.CLEAN);
        List<Set<UUID>> excluded = excludedPerCall(4);
        assertThat(excluded.get(0)).isEmpty();
        assertThat(excluded.get(1)).containsExactly(bad);
        assertThat(excluded.get(3)).hasSize(2);
        verify(metrics).jobFailure(JOB, FailureKind.PERSISTENT);
        verify(metrics).jobFailure(JOB, FailureKind.TRANSIENT);
        verify(metrics).jobRunClean(JOB);
        verify(metrics, never()).jobAborted(any());
    }

    @Test
    @DisplayName("aborts: the gauge read fails, a connection failure on an order, a failure naming no order")
    void aborts() {
        when(tx.earliestAcceptDue()).thenThrow(new DataAccessResourceFailureException("down"));
        assertThat(service.run()).isEqualTo(RunResult.ABORTED);
        verify(tx, never()).rejectOneOverdue(any());

        doReturn(Optional.empty()).when(tx).earliestAcceptDue();
        when(tx.rejectOneOverdue(any()))
                .thenThrow(failure(UUID.randomUUID(), new DataAccessResourceFailureException("down")))
                .thenThrow(new IllegalStateException("begin failed"));
        assertThat(service.run()).isEqualTo(RunResult.ABORTED);
        assertThat(service.run()).isEqualTo(RunResult.ABORTED);
        verify(metrics, times(3)).jobAborted(JOB);
        verify(metrics, never()).jobFailure(any(), any());
        verify(metrics, never()).jobRunClean(any());
    }
}
