package com.dotran.oms.order.application.service.delivery;

import com.dotran.oms.core.annotation.UseCase;
import com.dotran.oms.order.application.config.CheckoutProperties;
import com.dotran.oms.order.application.config.DeliveryQuoteProperties;
import com.dotran.oms.order.application.metrics.DeliveryQuoteMetrics;
import com.dotran.oms.order.application.support.DbFailures;
import com.dotran.oms.order.application.usecase.delivery.PurgeDeliveryQuotesUseCase;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * The purge job's run: batches, one transaction each, until nothing is left or the run budget is used up. A failure ends
 * the run; the next one goes on. What a checkout may still use is never deleted: the age is derived from how long a quote
 * is valid and how late a checkout may arrive, so raising a setting cannot delete valid quotes. Whether a quote is valid
 * never depends on this job.
 */
@UseCase
@RequiredArgsConstructor
@Slf4j
public class PurgeDeliveryQuotesService implements PurgeDeliveryQuotesUseCase {

    /** On top of valid-for and stale-after: clocks that differ and a placement that is being tried again. */
    static final Duration MARGIN = Duration.ofMinutes(50);

    private final DeliveryQuoteTransactions transactions;
    private final DeliveryQuoteProperties properties;
    private final CheckoutProperties checkoutProperties;
    private final DeliveryQuoteMetrics metrics;
    private final Clock clock;

    @Override
    public int run() {
        Instant start = clock.instant();
        Instant before = start.minus(properties.validFor()).minus(checkoutProperties.staleAfter()).minus(MARGIN);
        Instant deadline = start.plus(properties.purge().runBudget());
        int batchSize = properties.purge().batchSize();
        int purged = 0;
        try {
            int batch;
            do {
                batch = transactions.purge(before, batchSize);
                purged += batch;
                metrics.purged(batch);
            } while (batch == batchSize && clock.instant().isBefore(deadline));
        } catch (RuntimeException e) {
            metrics.purgeFailed();
            log.error("Delivery quote purge stopped after {} rows: cause={}", purged, DbFailures.describe(e));
        }
        if (purged > 0) {
            log.info("Delivery quotes purged: {}", purged);
        }
        return purged;
    }
}
