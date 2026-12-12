package com.dotran.oms.order.infrastructure.metrics;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("MicrometerMemberProjectionMetrics")
class MicrometerMemberProjectionMetricsTest {

    @Test
    @DisplayName("order.access.projection.applied / skipped exist from startup; failed is tagged by kind only")
    void counters() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        MicrometerMemberProjectionMetrics metrics = new MicrometerMemberProjectionMetrics(registry);
        assertThat(registry.get("order.access.projection.applied").counter().count()).isZero();

        metrics.applied();
        metrics.skipped();
        metrics.skipped();
        metrics.failedAttempt("TRANSIENT");
        metrics.failedAttempt("TRANSIENT");
        metrics.failedAttempt("OTHER");

        assertThat(registry.get("order.access.projection.applied").counter().count()).isEqualTo(1);
        assertThat(registry.get("order.access.projection.skipped").counter().count()).isEqualTo(2);
        assertThat(registry.get("order.access.projection.failed").tag("kind", "TRANSIENT").counter().count())
                .isEqualTo(2);
        assertThat(registry.get("order.access.projection.failed").tag("kind", "OTHER").counter().count()).isEqualTo(1);
        assertThat(registry.get("order.access.projection.failed").counter().getId().getTags())
                .allMatch(t -> t.getKey().equals("kind"));
    }
}
