package com.dotran.oms.order.application.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * {@code app.delivery-quotes} (application.yaml). {@code enabled}: off until the checkout opens. {@code budget}: all calls of
 * one request together. {@code permits}: order-quote calls at once on this instance. {@code maxInProgress}: requests at
 * once on this instance. {@code validFor}: how long a shown fee counts at placement.
 */
@ConfigurationProperties("app.delivery-quotes")
public record DeliveryQuoteProperties(Boolean enabled, Duration budget, Integer permits, Integer maxInProgress,
                                      Duration validFor, Purge purge) {

    public DeliveryQuoteProperties {
        enabled = enabled != null && enabled;
        budget = budget == null ? Duration.ofSeconds(5) : budget;
        permits = permits == null ? 1 : permits;
        maxInProgress = maxInProgress == null ? 10 : maxInProgress;
        validFor = validFor == null ? Duration.ofHours(24) : validFor;
        purge = purge == null ? new Purge(null, null, null) : purge;
        if (!positive(budget) || !positive(validFor) || permits < 1 || maxInProgress < 1) {
            throw new IllegalArgumentException(
                    "app.delivery-quotes: budget > 0, valid-for > 0, permits >= 1, max-in-progress >= 1");
        }
    }

    /** The purge job: {@code delay} between runs, rows per transaction, and the time after which no batch is started. */
    public record Purge(Duration delay, Integer batchSize, Duration runBudget) {

        public Purge {
            delay = delay == null ? Duration.ofHours(1) : delay;
            batchSize = batchSize == null ? 500 : batchSize;
            runBudget = runBudget == null ? Duration.ofSeconds(5) : runBudget;
            if (!positive(delay) || !positive(runBudget) || batchSize < 1 || batchSize > 1000) {
                throw new IllegalArgumentException(
                        "app.delivery-quotes.purge: delay > 0, run-budget > 0, batch-size 1..1000");
            }
        }
    }

    private static boolean positive(Duration d) {
        return !d.isNegative() && !d.isZero();
    }
}
