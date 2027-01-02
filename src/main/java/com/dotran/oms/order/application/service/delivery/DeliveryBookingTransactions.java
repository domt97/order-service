package com.dotran.oms.order.application.service.delivery;

import com.dotran.oms.order.application.config.DeliveryProperties;
import com.dotran.oms.order.application.repository.DeliveryRepository;
import com.dotran.oms.order.application.repository.DeliveryRepository.Claim;
import com.dotran.oms.order.application.repository.DeliveryRepository.Oldest;
import com.dotran.oms.order.application.repository.TransactionTimeoutRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;

import static com.dotran.oms.order.application.service.delivery.DeliveryQuoteTransactions.LOCK_TIMEOUT;
import static com.dotran.oms.order.application.service.delivery.DeliveryQuoteTransactions.STATEMENT_TIMEOUT;
import static com.dotran.oms.order.application.service.delivery.DeliveryQuoteTransactions.TRANSACTION_TIMEOUT_SECONDS;

/**
 * The booking job's transactions, in their own bean so the proxy applies {@code @Transactional}. The call to the partner
 * happens between {@link #claim} and the write of its answer, without a transaction or a connection. Except for
 * {@link #addMissing} they lock only the delivery.
 */
@Service
@RequiredArgsConstructor
public class DeliveryBookingTransactions {

    private final DeliveryRepository deliveries;
    private final TransactionTimeoutRepository timeouts;
    private final DeliveryProperties properties;
    private final Clock clock;

    @Transactional(readOnly = true, timeout = TRANSACTION_TIMEOUT_SECONDS)
    public Oldest oldest() {
        timeouts.applyLocal(LOCK_TIMEOUT, STATEMENT_TIMEOUT);
        return deliveries.oldest();
    }

    @Transactional(timeout = TRANSACTION_TIMEOUT_SECONDS)
    public int addMissing(int limit) {
        timeouts.applyLocal(LOCK_TIMEOUT, STATEMENT_TIMEOUT);
        return deliveries.insertMissing(limit, now());
    }

    /** The next delivery to book; for {@code lease} no other instance takes it. */
    @Transactional(timeout = TRANSACTION_TIMEOUT_SECONDS)
    public Optional<Claim> claim() {
        timeouts.applyLocal(LOCK_TIMEOUT, STATEMENT_TIMEOUT);
        return deliveries.claimBooking(now(), properties.lease());
    }

    @Transactional(timeout = TRANSACTION_TIMEOUT_SECONDS)
    public boolean booked(Claim claim, String partnerRef) {
        timeouts.applyLocal(LOCK_TIMEOUT, STATEMENT_TIMEOUT);
        return deliveries.booked(claim, partnerRef, now());
    }

    @Transactional(timeout = TRANSACTION_TIMEOUT_SECONDS)
    public boolean refused(Claim claim) {
        timeouts.applyLocal(LOCK_TIMEOUT, STATEMENT_TIMEOUT);
        return deliveries.refused(claim, now());
    }

    @Transactional(timeout = TRANSACTION_TIMEOUT_SECONDS)
    public boolean retry(Claim claim) {
        timeouts.applyLocal(LOCK_TIMEOUT, STATEMENT_TIMEOUT);
        Instant now = now();
        return deliveries.retry(claim, now.plus(delay(claim.attempts())), now);
    }

    /** {@code initial}, doubling with each failed attempt up to {@code max}. The exponent is capped against an overflow. */
    Duration delay(int failedAttempts) {
        Duration delay = properties.retryInitial().multipliedBy(1L << Math.min(Math.max(failedAttempts - 1, 0), 20));
        return delay.compareTo(properties.retryMax()) < 0 ? delay : properties.retryMax();
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS); // as Postgres stores it
    }
}
