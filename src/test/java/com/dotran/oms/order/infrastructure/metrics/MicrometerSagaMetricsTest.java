package com.dotran.oms.order.infrastructure.metrics;

import com.dotran.oms.order.application.metrics.SagaMetrics.FailureKind;
import com.dotran.oms.order.support.MutableClock;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class MicrometerSagaMetricsTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final MutableClock clock = new MutableClock(Instant.parse("2026-11-21T03:00:00Z"));
    private final MicrometerSagaMetrics metrics = new MicrometerSagaMetrics(registry, clock);

    private double gauge(String name, String... tags) {
        return registry.get(MicrometerSagaMetrics.PREFIX + name).tags(tags).gauge().value();
    }

    @Test
    @DisplayName("oldest-PENDING age: 0 before the first run and with nothing PENDING; else seconds since created_at")
    void oldestPending() {
        assertThat(gauge("oldest.pending.age.seconds")).isZero();
        metrics.oldestPendingCreatedAt(clock.instant().minusSeconds(400));
        assertThat(gauge("oldest.pending.age.seconds")).isEqualTo(400.0);
        metrics.oldestPendingCreatedAt(null);
        assertThat(gauge("oldest.pending.age.seconds")).isZero();
    }

    @Test
    @DisplayName("consecutive aborts: 0 at startup for both jobs, +1 per aborted run, reset by a clean run")
    void consecutiveAborts() {
        assertThat(gauge("job.consecutive.aborts", "job", "reserve-timeout")).isZero();
        assertThat(gauge("job.consecutive.aborts", "job", "stock-resend")).isZero();
        metrics.jobAborted("stock-resend");
        metrics.jobAborted("stock-resend");
        assertThat(gauge("job.consecutive.aborts", "job", "stock-resend")).isEqualTo(2.0);
        metrics.jobFailure("stock-resend", FailureKind.TRANSIENT);
        metrics.jobRunClean("stock-resend");
        assertThat(gauge("job.consecutive.aborts", "job", "stock-resend")).isZero();
        assertThat(registry.get(MicrometerSagaMetrics.PREFIX + "job.failure").tags("kind", "TRANSIENT").counter()
                .count()).isEqualTo(1.0);
    }

    @Test
    @DisplayName("oldest overdue: 0 before the first run, with nothing waiting and while the earliest deadline is ahead; else seconds past it")
    void oldestOverdue() {
        assertThat(gauge("acceptance.oldest.overdue.seconds")).isZero();
        metrics.earliestAcceptDue(clock.instant().plusSeconds(60));
        assertThat(gauge("acceptance.oldest.overdue.seconds")).isZero();
        metrics.earliestAcceptDue(clock.instant().minusSeconds(90));
        assertThat(gauge("acceptance.oldest.overdue.seconds")).isEqualTo(90.0);
        metrics.earliestAcceptDue(null);
        assertThat(gauge("acceptance.oldest.overdue.seconds")).isZero();
    }

    @Test
    @DisplayName("accept-deadline: its abort gauge exists from startup; decisions counted by actor (and reason)")
    void acceptance() {
        assertThat(gauge("job.consecutive.aborts", "job", "accept-deadline")).isZero();
        metrics.accepted("STORE");
        metrics.storeRejected("SYSTEM", com.dotran.oms.order.domain.enums.StoreRejectReason.ACCEPT_TIMEOUT);
        assertThat(registry.get(MicrometerSagaMetrics.PREFIX + "acceptance.accepted").tags("actor", "STORE")
                .counter().count()).isEqualTo(1.0);
        assertThat(registry.get(MicrometerSagaMetrics.PREFIX + "acceptance.rejected")
                .tags("actor", "SYSTEM", "reason", "ACCEPT_TIMEOUT").counter().count()).isEqualTo(1.0);
    }
}
