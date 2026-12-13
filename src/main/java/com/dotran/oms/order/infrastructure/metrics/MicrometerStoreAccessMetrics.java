package com.dotran.oms.order.infrastructure.metrics;

import com.dotran.oms.order.application.metrics.StoreAccessMetrics;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

/** {@link StoreAccessMetrics} on Micrometer: one counter, no tags. */
@Component
public class MicrometerStoreAccessMetrics implements StoreAccessMetrics {

    static final String DENIED = "order.access.denied";

    private final Counter denied;

    public MicrometerStoreAccessMetrics(MeterRegistry registry) {
        this.denied = Counter.builder(DENIED)
                .description("Store-order calls refused: the caller's access does not cover the store")
                .register(registry);
    }

    @Override
    public void denied() {
        denied.increment();
    }
}
