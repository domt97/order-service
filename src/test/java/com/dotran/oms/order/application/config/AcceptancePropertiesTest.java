package com.dotran.oms.order.application.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AcceptancePropertiesTest {

    @Test
    @DisplayName("defaults: window 5 min; job on, every 10 s, 50 orders, 5 s budget")
    void defaults() {
        AcceptanceProperties p = AcceptanceProperties.defaults();
        assertThat(p.window()).isEqualTo(Duration.ofMinutes(5));
        assertThat(p.job()).isEqualTo(new AcceptanceProperties.Job(Duration.ofSeconds(10), true, 50,
                Duration.ofSeconds(5)));
    }

    @Test
    @DisplayName("refused: window, delay or budget not > 0; batch size outside 1..50")
    void refused() {
        assertThatThrownBy(() -> new AcceptanceProperties(Duration.ZERO, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AcceptanceProperties.Job(Duration.ZERO, null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AcceptanceProperties.Job(null, null, 51, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AcceptanceProperties.Job(null, null, 0, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AcceptanceProperties.Job(null, null, null, Duration.ofSeconds(-1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(new AcceptanceProperties.Job(null, false, null, null).enabled()).isFalse();
    }
}
