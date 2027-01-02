package com.dotran.oms.order.application.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DeliveryPropertiesTest {

    private static final Duration S10 = Duration.ofSeconds(10);

    @Test
    @DisplayName("the defaults are the documented ones")
    void defaults() {
        DeliveryProperties p = DeliveryProperties.defaults();
        assertThat(p).isEqualTo(new DeliveryProperties(S10, Duration.ofSeconds(60), Duration.ofSeconds(30),
                Duration.ofMinutes(10), new DeliveryProperties.Job(Duration.ofSeconds(5), true, Duration.ofSeconds(5),
                Duration.ofMinutes(1))));
    }

    @Test
    @DisplayName("a lease shorter than two calls, a max below the first retry or a zero delay: no start")
    void refused() {
        assertThatThrownBy(() -> new DeliveryProperties(S10, Duration.ofSeconds(19), null, null, null))
                .hasMessageContaining("lease");
        assertThatThrownBy(() -> new DeliveryProperties(Duration.ZERO, null, null, null, null))
                .hasMessageContaining("call-timeout");
        assertThatThrownBy(() -> new DeliveryProperties(null, null, S10, Duration.ofSeconds(9), null))
                .hasMessageContaining("retry-max");
        assertThatThrownBy(() -> new DeliveryProperties.Job(Duration.ZERO, null, null, null))
                .hasMessageContaining("delay");
    }
}
