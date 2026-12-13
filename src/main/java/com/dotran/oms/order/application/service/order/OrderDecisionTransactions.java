package com.dotran.oms.order.application.service.order;

import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.order.application.config.StockSagaProperties;
import com.dotran.oms.order.application.event.StockCommandFactory;
import com.dotran.oms.order.application.metrics.SagaMetrics;
import com.dotran.oms.order.application.repository.OrderRepository;
import com.dotran.oms.order.application.repository.OrderTransition;
import com.dotran.oms.order.application.repository.OutboxEventRepository;
import com.dotran.oms.order.application.repository.StoreDayCounterRepository;
import com.dotran.oms.order.application.repository.TransactionTimeoutRepository;
import com.dotran.oms.order.domain.enums.OrderStatus;
import com.dotran.oms.order.domain.enums.StockState;
import com.dotran.oms.order.domain.enums.StoreRejectReason;
import com.dotran.oms.order.domain.model.Order;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * The write side of the store's decisions: the reject shared by staff and the deadline job (one code path), and the
 * job's per-order transaction. Lock
 * order (ADR 0007): the caller locked the one order row; this takes one daily counter after it and never the checkout,
 * so it cannot close a cycle with the reply handlers (checkout → orders → counters).
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class OrderDecisionTransactions {

    static final Duration LOCK_TIMEOUT = Duration.ofSeconds(2);
    static final Duration STATEMENT_TIMEOUT = Duration.ofSeconds(3);
    /** A REST call's transaction, and the gauge read. */
    static final int REST_TIMEOUT_SECONDS = 5;
    /** One deadline-job step. */
    static final int JOB_TIMEOUT_SECONDS = 10;

    static final String STORE = "STORE";
    static final String SYSTEM = "SYSTEM";
    static final String STORE_REJECTED = "STORE_REJECTED";
    static final String ACCEPT_TIMEOUT = "ACCEPT_TIMEOUT";

    private final OrderRepository orders;
    private final StoreDayCounterRepository counters;
    private final OutboxEventRepository outbox;
    private final StockCommandFactory commands;
    private final StockSagaProperties properties;
    private final SagaMetrics metrics;
    private final TransactionTimeoutRepository timeouts;
    private final Clock clock;

    /**
     * Deadline job, one order (BR-ORD-08, BR-ORD-16): the waiting order longest past its deadline, not in
     * {@code excluded}, SKIP LOCKED (instances split the work), rejected for ACCEPT_TIMEOUT by SYSTEM through
     * {@link #reject}. False when none is due. A failure after the lock throws {@link OverdueRejectFailure} naming the
     * order. A staff accept and this step never both apply: accept needs {@code accept_due_at > now}, this
     * {@code <= now}, and both hold the row lock.
     */
    @Transactional(timeout = JOB_TIMEOUT_SECONDS)
    public boolean rejectOneOverdue(Set<UUID> excluded) {
        timeouts.applyLocal(LOCK_TIMEOUT, STATEMENT_TIMEOUT);
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS); // as Postgres stores it
        Optional<Order> due = orders.lockNextOverdue(now, excluded);
        if (due.isEmpty()) {
            return false;
        }
        Order order = due.get();
        try {
            reject(order, SYSTEM, null, StoreRejectReason.ACCEPT_TIMEOUT, ACCEPT_TIMEOUT, now);
        } catch (RuntimeException e) {
            throw new OverdueRejectFailure(order.id(), order.merchantId(), e);
        }
        return true;
    }

    /** The overdue gauge's value, read at the start of each deadline-job run. */
    @Transactional(readOnly = true, timeout = REST_TIMEOUT_SECONDS)
    public Optional<Instant> earliestAcceptDue() {
        timeouts.applyLocal(LOCK_TIMEOUT, STATEMENT_TIMEOUT);
        return orders.earliestAcceptDue();
    }

    /**
     * PLACED/CONFIRMED → REJECTED/RELEASE_SENT for an order the caller locked (BR-ORD-06, BR-ORD-08): the code, the
     * decision time, a Release with restock = true (decision Q-H) that the re-send job repeats until inventory answers,
     * and the store's daily slot back. The guarded update cannot miss on a locked row in that state: if it does, the
     * state was read wrong and this throws (the caller's transaction rolls back). {@code actorUserId} is the staff
     * member's subject for a STORE reject and null for a SYSTEM one (anything else: IllegalArgumentException, nothing
     * written).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void reject(Order locked, String actor, UserId actorUserId, StoreRejectReason reason, String releaseReason,
                       Instant now) {
        if (STORE.equals(actor) != (actorUserId != null)) {
            throw new IllegalArgumentException("A STORE reject names its user, a SYSTEM one none");
        }
        boolean moved = orders.transition(OrderTransition.storeDecision(locked.storeId())
                .orderId(locked.id()).merchantId(locked.merchantId()).checkoutId(locked.checkoutId())
                .fromStatus(OrderStatus.PLACED).fromStock(StockState.CONFIRMED)
                .toStatus(OrderStatus.REJECTED).toStock(StockState.RELEASE_SENT).now(now)
                .stockDueAt(now.plus(properties.resendInitial()))
                .releaseRestock(true).releaseReason(releaseReason)
                .rejectReason(reason).decidedAt(now)
                .actor(actor).reason(reason.name()).actorUserId(actorUserId)
                .build());
        if (!moved) {
            throw new IllegalStateException("Locked order not PLACED/CONFIRMED: orderId=" + locked.id().getValue());
        }
        if (!counters.giveBack(locked.storeId(), locked.localDate(), locked.merchantId())) {
            log.error("Daily slot not given back (count 0 or another merchant's row): merchantId={} storeId={} "
                    + "orderId={}", locked.merchantId().getValue(), locked.storeId().getValue(), locked.id().getValue());
            metrics.counterGiveBackMissed();
        }
        outbox.saveAll(List.of(commands.release(locked, true, releaseReason, now)));
        metrics.storeRejected(actor, reason);
        log.info("Order rejected: orderId={} merchantId={} storeId={} actor={} reason={}", locked.id().getValue(),
                locked.merchantId().getValue(), locked.storeId().getValue(), actor, reason);
    }
}
