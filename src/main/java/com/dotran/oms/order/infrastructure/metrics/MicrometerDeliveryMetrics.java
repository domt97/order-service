package com.dotran.oms.order.infrastructure.metrics;

import com.dotran.oms.order.application.metrics.DeliveryMetrics;
import com.dotran.oms.order.application.repository.DeliveryRepository.Oldest;
import com.dotran.oms.order.domain.enums.DeliveryProblem;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

/**
 * {@link DeliveryMetrics} on Micrometer. The ages are computed from times cached by the booking job (a metrics read never
 * runs SQL); 0 when there is none or before the first run.
 */
@Component
public class MicrometerDeliveryMetrics implements DeliveryMetrics {

    static final String PREFIX = "order.delivery.";

    private final MeterRegistry registry;
    private final Clock clock;
    private final AtomicReference<Oldest> oldest = new AtomicReference<>(new Oldest(null, null, null));

    public MicrometerDeliveryMetrics(MeterRegistry registry, Clock clock) {
        this.registry = registry;
        this.clock = clock;
        age("booking.oldest.due.seconds", "Age of the oldest delivery that is not booked", Oldest::bookingDue);
        age("pickup.oldest.waiting.seconds", "How long the oldest order that is ready waits for its driver",
                Oldest::readyForPickUp);
        age("oldest.on.its.way.seconds", "How long the oldest order is on its way", Oldest::onItsWay);
    }

    private void age(String name, String description, Function<Oldest, Instant> since) {
        Gauge.builder(PREFIX + name, this, m -> {
            Instant at = since.apply(m.oldest.get());
            return at == null ? 0 : Math.max(0, Duration.between(at, m.clock.instant()).toMillis() / 1000.0);
        }).description(description).register(registry);
    }

    private Counter counter(String name, String... tags) {
        return Counter.builder(PREFIX + name).tags(tags).register(registry);
    }

    @Override
    public void booking(BookingResult result) {
        counter("bookings", "result", result.name()).increment();
    }

    @Override
    public void bookingStuck() {
        counter("booking.attempts.over3").increment();
    }

    @Override
    public void feeMissing() {
        counter("fee.missing").increment();
    }

    @Override
    public void addedLate(int count) {
        counter("added.late").increment(count);
    }

    @Override
    public void problem(DeliveryProblem problem) {
        counter("problem", "kind", problem.name()).increment();
    }

    @Override
    public void unknownReport() {
        counter("report.unknown").increment();
    }

    @Override
    public void cashDiffers() {
        counter("cash.differs").increment();
    }

    @Override
    public void oldest(Oldest value) {
        oldest.set(value);
    }
}
