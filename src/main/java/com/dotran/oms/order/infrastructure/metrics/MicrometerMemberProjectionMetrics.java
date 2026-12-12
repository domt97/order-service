package com.dotran.oms.order.infrastructure.metrics;

import com.dotran.oms.order.application.metrics.MemberProjectionMetrics;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

/** {@link MemberProjectionMetrics} on Micrometer. The only tag is the failure kind: never an id. */
@Component
public class MicrometerMemberProjectionMetrics implements MemberProjectionMetrics {

    static final String PREFIX = "order.access.projection.";

    private final MeterRegistry registry;
    private final Counter applied;
    private final Counter skipped;

    public MicrometerMemberProjectionMetrics(MeterRegistry registry) {
        this.registry = registry;
        this.applied = Counter.builder(PREFIX + "applied").description("Membership snapshots stored")
                .register(registry);
        this.skipped = Counter.builder(PREFIX + "skipped").description("Membership snapshots already stored or older")
                .register(registry);
    }

    @Override
    public void applied() {
        applied.increment();
    }

    @Override
    public void skipped() {
        skipped.increment();
    }

    @Override
    public void failedAttempt(String kind) {
        Counter.builder(PREFIX + "failed").tag("kind", kind)
                .description("Failed delivery attempts of MerchantMemberChanged records").register(registry).increment();
    }
}
