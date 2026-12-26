package com.dotran.oms.order.infrastructure.metrics;

import com.dotran.oms.order.domain.enums.DeliveryQuoteOutcome;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("MicrometerDeliveryQuoteMetrics")
class MicrometerDeliveryQuoteMetricsTest {

    @Test
    @DisplayName("all counters are there with 0 from the start, one per outcome")
    void counters() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        MicrometerDeliveryQuoteMetrics metrics = new MicrometerDeliveryQuoteMetrics(registry);
        for (DeliveryQuoteOutcome outcome : DeliveryQuoteOutcome.values()) {
            assertThat(registry.get("order.delivery.quotes").tag("outcome", outcome.name()).counter().count()).isZero();
        }
        metrics.answered(DeliveryQuoteOutcome.STORE_UNAVAILABLE);
        metrics.busy();
        metrics.purged(7);
        metrics.purgeFailed();
        assertThat(registry.get("order.delivery.quotes").tag("outcome", "STORE_UNAVAILABLE").counter().count()).isEqualTo(1);
        assertThat(registry.get("order.delivery.quotes.busy").counter().count()).isEqualTo(1);
        assertThat(registry.get("order.delivery.quote.purged").counter().count()).isEqualTo(7);
        assertThat(registry.get("order.delivery.quote.purge.failed").counter().count()).isEqualTo(1);
    }
}
