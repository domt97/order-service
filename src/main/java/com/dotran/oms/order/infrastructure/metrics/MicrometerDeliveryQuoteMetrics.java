package com.dotran.oms.order.infrastructure.metrics;

import com.dotran.oms.order.application.metrics.DeliveryQuoteMetrics;
import com.dotran.oms.order.domain.enums.DeliveryQuoteOutcome;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

import java.util.EnumMap;
import java.util.Map;

/** {@link DeliveryQuoteMetrics} on Micrometer. All counters exist from the start, so an alert sees 0 and not nothing. */
@Component
public class MicrometerDeliveryQuoteMetrics implements DeliveryQuoteMetrics {

    static final String QUOTES = "order.delivery.quotes";
    static final String BUSY = "order.delivery.quotes.busy";
    static final String PURGED = "order.delivery.quote.purged";
    static final String PURGE_FAILED = "order.delivery.quote.purge.failed";

    private final Map<DeliveryQuoteOutcome, Counter> answered = new EnumMap<>(DeliveryQuoteOutcome.class);
    private final Counter busy;
    private final Counter purged;
    private final Counter purgeFailed;

    public MicrometerDeliveryQuoteMetrics(MeterRegistry registry) {
        for (DeliveryQuoteOutcome outcome : DeliveryQuoteOutcome.values()) {
            answered.put(outcome, Counter.builder(QUOTES).tag("outcome", outcome.name())
                    .description("Stores answered in delivery quote requests").register(registry));
        }
        this.busy = Counter.builder(BUSY).description("Delivery quote requests refused: too many in progress")
                .register(registry);
        this.purged = Counter.builder(PURGED).description("Old delivery quotes deleted").register(registry);
        this.purgeFailed = Counter.builder(PURGE_FAILED).description("Delivery quote purge runs ended by a failure")
                .register(registry);
    }

    @Override
    public void answered(DeliveryQuoteOutcome outcome) {
        answered.get(outcome).increment();
    }

    @Override
    public void busy() {
        busy.increment();
    }

    @Override
    public void purged(int rows) {
        purged.increment(rows);
    }

    @Override
    public void purgeFailed() {
        purgeFailed.increment();
    }
}
