package com.dotran.oms.order.infrastructure.metrics;

import com.dotran.oms.order.application.repository.DeliveryRepository.Oldest;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

class MicrometerDeliveryMetricsTest {

    private static final Instant NOW = Instant.parse("2027-01-02T03:00:00Z");

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final MicrometerDeliveryMetrics metrics = new MicrometerDeliveryMetrics(registry,
            Clock.fixed(NOW, ZoneOffset.UTC));

    private double gauge(String name) {
        return registry.get("order.delivery." + name).gauge().value();
    }

    @Test
    @DisplayName("each age comes from its own time; 0 before the first run and when there is none")
    void ages() {
        assertThat(gauge("booking.oldest.due.seconds")).isZero();
        metrics.oldest(new Oldest(NOW.minusSeconds(10), NOW.minusSeconds(20), NOW.minusSeconds(30)));
        assertThat(gauge("booking.oldest.due.seconds")).isEqualTo(10);
        assertThat(gauge("pickup.oldest.waiting.seconds")).isEqualTo(20);
        assertThat(gauge("oldest.on.its.way.seconds")).isEqualTo(30);
        metrics.oldest(new Oldest(null, null, null));
        assertThat(gauge("oldest.on.its.way.seconds")).isZero();
    }
}
