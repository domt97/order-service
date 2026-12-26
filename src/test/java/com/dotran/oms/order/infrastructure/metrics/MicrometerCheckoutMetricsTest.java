package com.dotran.oms.order.infrastructure.metrics;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("MicrometerCheckoutMetrics")
class MicrometerCheckoutMetricsTest {

    @Test
    @DisplayName("order.checkout.expired: there with 0 from the start, no tags, +1 per stored key")
    void expired() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        MicrometerCheckoutMetrics metrics = new MicrometerCheckoutMetrics(registry);
        assertThat(registry.get("order.checkout.expired").counter().count()).isZero();
        metrics.expired();
        assertThat(registry.get("order.checkout.expired").counter().count()).isEqualTo(1.0);
        assertThat(registry.get("order.checkout.expired").counter().getId().getTags()).isEmpty();
    }
}
