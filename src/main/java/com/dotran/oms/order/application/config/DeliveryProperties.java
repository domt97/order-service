package com.dotran.oms.order.application.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * {@code app.delivery} (application.yaml): the booking of accepted orders with the delivery partner (BR-FUL-03).
 * {@code callTimeout}: one call to the partner at most. {@code lease}: how long a row stays with the instance that calls,
 * longer than the call and the write after it. {@code retryInitial} / {@code retryMax}: the next try after a failure,
 * doubling to the max; never given up. {@code job}: its {@code delay}, {@code enabled} (kill switch, default on),
 * {@code runBudget} (checked before each call) and {@code missingDelay} (how often it looks for accepted orders without a
 * delivery).
 */
@ConfigurationProperties("app.delivery")
public record DeliveryProperties(Duration callTimeout, Duration lease, Duration retryInitial, Duration retryMax, Job job) {

    public DeliveryProperties {
        callTimeout = callTimeout == null ? Duration.ofSeconds(10) : callTimeout;
        lease = lease == null ? Duration.ofSeconds(60) : lease;
        retryInitial = retryInitial == null ? Duration.ofSeconds(30) : retryInitial;
        retryMax = retryMax == null ? Duration.ofMinutes(10) : retryMax;
        job = job == null ? new Job(null, null, null, null) : job;
        if (callTimeout.isNegative() || callTimeout.isZero() || lease.compareTo(callTimeout.multipliedBy(2)) < 0) {
            throw new IllegalArgumentException("app.delivery: call-timeout > 0 and lease >= 2 x call-timeout required");
        }
        if (retryInitial.isNegative() || retryInitial.isZero() || retryMax.compareTo(retryInitial) < 0) {
            throw new IllegalArgumentException("app.delivery: retry-initial > 0 and retry-max >= retry-initial required");
        }
    }

    /** The defaults (tests). */
    public static DeliveryProperties defaults() {
        return new DeliveryProperties(null, null, null, null, null);
    }

    public record Job(Duration delay, Boolean enabled, Duration runBudget, Duration missingDelay) {

        public Job {
            delay = delay == null ? Duration.ofSeconds(5) : delay;
            enabled = enabled == null || enabled;
            runBudget = runBudget == null ? Duration.ofSeconds(5) : runBudget;
            missingDelay = missingDelay == null ? Duration.ofMinutes(1) : missingDelay;
            if (delay.isNegative() || delay.isZero() || runBudget.isNegative() || runBudget.isZero()
                    || missingDelay.isNegative()) {
                throw new IllegalArgumentException("app.delivery.job: delay > 0, run-budget > 0, missing-delay >= 0");
            }
        }
    }
}
