package com.dotran.oms.order.application.service.delivery;

import com.dotran.oms.core.annotation.UseCase;
import com.dotran.oms.order.application.client.DeliveryPartnerClient;
import com.dotran.oms.order.application.client.DeliveryPartnerClient.Booked;
import com.dotran.oms.order.application.client.DeliveryPartnerClient.BookingAnswer;
import com.dotran.oms.order.application.client.DeliveryPartnerClient.Failed;
import com.dotran.oms.order.application.client.DeliveryPartnerClient.Refused;
import com.dotran.oms.order.application.config.DeliveryProperties;
import com.dotran.oms.order.application.metrics.DeliveryMetrics;
import com.dotran.oms.order.application.metrics.DeliveryMetrics.BookingResult;
import com.dotran.oms.order.application.metrics.SagaMetrics;
import com.dotran.oms.order.application.metrics.SagaMetrics.FailureKind;
import com.dotran.oms.order.application.repository.DeliveryRepository.Claim;
import com.dotran.oms.order.application.support.DbFailures;
import com.dotran.oms.order.application.usecase.delivery.BookDeliveriesUseCase;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;

/**
 * The booking job's run (BR-FUL-03, ADR 0007). Not {@code @Transactional}: the gauges, also while the job is switched off or
 * there is no partner, so the alerts still see orders nobody fetches; then deliveries for accepted orders that have none;
 * then one delivery after the other until the run budget is used up, so a partner that hangs costs one call more.
 * <p>
 * Each delivery is claimed in one transaction, the partner is called without any, and the answer is written in a second one
 * that applies only while the claim still counts. An instance that dies in between leaves the row leased: it is booked again
 * after the lease with the same order id, which is the same booking for the partner. A failed call is tried again without an
 * end; a refusal is final.
 */
@UseCase
@RequiredArgsConstructor
@Slf4j
public class BookDeliveriesService implements BookDeliveriesUseCase {

    static final String JOB = "delivery-booking";
    /** From this failed attempt on it is an ERROR; the store sees it from the same attempt on (its order view). */
    static final int ERROR_FROM_ATTEMPT = 3;
    static final int MISSING_BATCH = 50;
    /** {@code deliveries.partner_ref}. */
    static final int MAX_PARTNER_REF = 100;

    private final DeliveryBookingTransactions transactions;
    private final DeliveryPartnerClient partner;
    private final DeliveryProperties properties;
    private final DeliveryMetrics metrics;
    private final SagaMetrics jobs;
    private final Clock clock;

    /** Only the scheduler's thread of this job uses it. */
    private volatile Instant nextMissing = Instant.MIN;

    @Override
    public RunResult run() {
        try {
            metrics.oldest(transactions.oldest());
            if (!properties.job().enabled() || !partner.configured()) {
                return RunResult.DISABLED;
            }
            Instant start = clock.instant();
            addMissing(start);
            Instant deadline = start.plus(properties.job().runBudget());
            boolean more = true;
            while (more && clock.instant().isBefore(deadline)) {
                more = bookNext();
            }
        } catch (RuntimeException e) {
            log.error("Delivery booking run stopped: cause={}", DbFailures.describe(e));
            jobs.jobAborted(JOB);
            return RunResult.ABORTED;
        }
        jobs.jobRunClean(JOB);
        return RunResult.CLEAN;
    }

    private void addMissing(Instant now) {
        if (now.isBefore(nextMissing)) {
            return;
        }
        int added;
        try {
            added = transactions.addMissing(MISSING_BATCH);
        } catch (RuntimeException e) {
            if (DbFailures.isConnectionFailure(e)) {
                throw e;
            }
            // It must not keep the deliveries that exist from being booked.
            FailureKind kind = DbFailures.kind(e);
            log.error("Looking for orders without a delivery failed ({}): cause={}", kind, DbFailures.describe(e));
            jobs.jobFailure(JOB, kind);
            nextMissing = now.plus(properties.job().missingDelay());
            return;
        }
        if (added < MISSING_BATCH) {
            nextMissing = now.plus(properties.job().missingDelay()); // otherwise there may be more: again in the next run
        }
        if (added > 0) {
            log.warn("Deliveries added for accepted orders that had none: {}", added);
            metrics.addedLate(added);
        }
    }

    /** False when nothing is due. A failed claim names no order and ends the run. */
    private boolean bookNext() {
        Optional<Claim> claimed = transactions.claim();
        if (claimed.isEmpty()) {
            return false;
        }
        Claim claim = claimed.get();
        BookingAnswer answer = call(claim);
        try {
            write(claim, answer);
        } catch (RuntimeException e) {
            if (DbFailures.isConnectionFailure(e)) {
                throw e;
            }
            // The row stays leased and is booked again after the lease.
            FailureKind kind = DbFailures.kind(e);
            log.error("The partner's answer was not stored ({}): orderId={} merchantId={} cause={}", kind,
                    claim.orderId().getValue(), claim.merchantId().getValue(), DbFailures.describe(e));
            jobs.jobFailure(JOB, kind);
        }
        return true;
    }

    private BookingAnswer call(Claim claim) {
        try {
            return partner.book(claim.booking(), properties.callTimeout());
        } catch (RuntimeException e) {
            // The client promises not to throw. Its message could hold the address: only the class.
            return new Failed(e.getClass().getSimpleName());
        }
    }

    private void write(Claim claim, BookingAnswer answer) {
        if (answer instanceof Booked booked) {
            metrics.booking(BookingResult.BOOKED);
            if (transactions.booked(claim, partnerRef(claim, booked))) {
                log.info("Delivery booked: orderId={} merchantId={} attempt={}", claim.orderId().getValue(),
                        claim.merchantId().getValue(), claim.attempts());
                return;
            }
        } else if (answer instanceof Refused refused) {
            metrics.booking(BookingResult.REFUSED);
            if (transactions.refused(claim)) {
                log.error("Delivery refused by the partner ({}): orderId={} merchantId={}", refused.why(),
                        claim.orderId().getValue(), claim.merchantId().getValue());
                return;
            }
        } else {
            metrics.booking(BookingResult.FAILED);
            if (transactions.retry(claim)) {
                failed(claim, ((Failed) answer).why());
                return;
            }
        }
        log.info("The partner's answer came too late and changed nothing: orderId={}", claim.orderId().getValue());
    }

    /** A number longer than the column must not lose the booking: the order id is the key, the number only helps people. */
    private static String partnerRef(Claim claim, Booked booked) {
        String ref = booked.partnerRef();
        if (ref == null || ref.length() <= MAX_PARTNER_REF) {
            return ref;
        }
        log.warn("The partner's number is too long and not kept: orderId={} length={}", claim.orderId().getValue(),
                ref.length());
        return null;
    }

    private void failed(Claim claim, String why) {
        if (claim.attempts() < ERROR_FROM_ATTEMPT) {
            log.warn("Delivery not booked ({}), tried again: orderId={} merchantId={} attempt={}", why,
                    claim.orderId().getValue(), claim.merchantId().getValue(), claim.attempts());
            return;
        }
        log.error("Delivery still not booked ({}), tried again: orderId={} merchantId={} attempt={}", why,
                claim.orderId().getValue(), claim.merchantId().getValue(), claim.attempts());
        metrics.bookingStuck();
    }
}
