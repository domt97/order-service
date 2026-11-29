package com.dotran.oms.order.application.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * {@code app.acceptance} (application.yaml): the store's answer to an order (BR-ORD-08, BR-ORD-16). {@code window}: how
 * long a store without auto-accept has to accept an order once its stock is confirmed; after it the deadline job
 * rejects the order for ACCEPT_TIMEOUT and releases its stock. {@code job}: that job's {@code delay} between runs,
 * {@code enabled} (kill switch, default on), {@code batchSize} (orders per run, 1..50) and {@code runBudget} (checked
 * before each order). There is no startup grace (decision Q-G).
 */
@ConfigurationProperties("app.acceptance")
public record AcceptanceProperties(Duration window, Job job) {

    public AcceptanceProperties {
        window = window == null ? Duration.ofMinutes(5) : window;
        job = job == null ? Job.defaults() : job;
        if (window.isNegative() || window.isZero()) {
            throw new IllegalArgumentException("app.acceptance.window must be > 0");
        }
    }

    /** The defaults (tests). */
    public static AcceptanceProperties defaults() {
        return new AcceptanceProperties(null, null);
    }

    public record Job(Duration delay, Boolean enabled, Integer batchSize, Duration runBudget) {

        public Job {
            delay = delay == null ? Duration.ofSeconds(10) : delay;
            enabled = enabled == null || enabled;
            batchSize = batchSize == null ? 50 : batchSize;
            runBudget = runBudget == null ? Duration.ofSeconds(5) : runBudget;
            if (delay.isNegative() || delay.isZero() || runBudget.isNegative() || runBudget.isZero() || batchSize < 1
                    || batchSize > 50) {
                throw new IllegalArgumentException("app.acceptance.job: delay > 0, run-budget > 0, batch-size 1..50");
            }
        }

        static Job defaults() {
            return new Job(null, null, null, null);
        }
    }
}
