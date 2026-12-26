package com.dotran.oms.order.infrastructure.metrics;

import com.dotran.oms.order.application.metrics.CheckoutMetrics;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

/** {@link CheckoutMetrics} on Micrometer: one counter, no tags. */
@Component
public class MicrometerCheckoutMetrics implements CheckoutMetrics {

    static final String EXPIRED = "order.checkout.expired";

    private final Counter expired;

    public MicrometerCheckoutMetrics(MeterRegistry registry) {
        this.expired = Counter.builder(EXPIRED)
                .description("Checkout keys stored as EXPIRED: they had no stored outcome")
                .register(registry);
    }

    @Override
    public void expired() {
        expired.increment();
    }
}
