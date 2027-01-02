package com.dotran.oms.order.application.service.order;

import java.util.Objects;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.order.application.service.access.StoreAccessGuard;
import com.dotran.oms.order.application.service.delivery.DeliveryBookings;
import com.dotran.oms.core.annotation.UseCase;
import com.dotran.oms.core.exception.NotFoundException;
import com.dotran.oms.order.application.command.order.StoreOrderRef;
import com.dotran.oms.order.application.dto.order.StoreOrderView;
import com.dotran.oms.order.application.metrics.SagaMetrics;
import com.dotran.oms.order.application.repository.OrderRepository;
import com.dotran.oms.order.application.repository.OrderTransition;
import com.dotran.oms.order.application.repository.StoreOrderViewRepository;
import com.dotran.oms.order.application.repository.TransactionTimeoutRepository;
import com.dotran.oms.order.application.usecase.order.AcceptOrderUseCase;
import com.dotran.oms.order.domain.enums.OrderStatus;
import com.dotran.oms.order.domain.enums.StockState;
import com.dotran.oms.order.domain.enums.StoreDecisionCheck;
import com.dotran.oms.order.domain.exception.StoreDecisionException;
import com.dotran.oms.order.domain.model.Order;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

import static com.dotran.oms.order.application.service.order.OrderDecisionTransactions.LOCK_TIMEOUT;
import static com.dotran.oms.order.application.service.order.OrderDecisionTransactions.REST_TIMEOUT_SECONDS;
import static com.dotran.oms.order.application.service.order.OrderDecisionTransactions.STATEMENT_TIMEOUT;
import static com.dotran.oms.order.application.service.order.OrderDecisionTransactions.STORE;

/**
 * Staff accept (BR-ORD-08): decided on the order row locked by merchant and store, then a guarded update that also
 * requires the store and {@code accept_due_at > now}, so the deadline job (which needs {@code <= now}) and an accept
 * can never both apply. Its delivery is ordered in the same transaction ({@link DeliveryBookings}). No counter, no
 * message: the stock was confirmed at placement. The caller's store access is checked first ({@link StoreAccessGuard},
 * 404), before the order row is locked; the history row names the caller.
 */
@UseCase
@RequiredArgsConstructor
@Slf4j
public class AcceptOrderService implements AcceptOrderUseCase {

    static final String STORE_ACCEPT = "STORE_ACCEPT";

    private final OrderRepository orders;
    private final StoreOrderViewRepository views;
    private final TransactionTimeoutRepository timeouts;
    private final SagaMetrics metrics;
    private final DeliveryBookings bookings;
    private final StoreAccessGuard guard;
    private final Clock clock;

    @Override
    @Transactional(timeout = REST_TIMEOUT_SECONDS)
    public StoreOrderView accept(StoreOrderRef ref, UserId actor) {
        Objects.requireNonNull(actor, "actor");
        timeouts.applyLocal(LOCK_TIMEOUT, STATEMENT_TIMEOUT);
        guard.require(actor, ref.merchantId(), ref.storeId());
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS); // as Postgres stores it
        Order order = orders.lockVisible(ref.orderId(), ref.merchantId(), ref.storeId())
                .orElseThrow(() -> new NotFoundException(StoreOrderQueryService.NOT_FOUND));
        StoreDecisionCheck check = order.acceptCheck(now);
        switch (check) {
            case APPLY -> apply(order, actor, now);
            case ALREADY_DONE -> log.info("Accept repeated: orderId={}", order.id().getValue());
            default -> throw StoreDecisionException.accept(check);
        }
        return views.find(ref).orElseThrow(() -> new IllegalStateException("Accepted order not readable: orderId="
                + order.id().getValue()));
    }

    private void apply(Order order, UserId actor, Instant now) {
        boolean moved = orders.transition(OrderTransition.storeDecision(order.storeId())
                .orderId(order.id()).merchantId(order.merchantId()).checkoutId(order.checkoutId())
                .fromStatus(OrderStatus.PLACED).fromStock(StockState.CONFIRMED)
                .toStatus(OrderStatus.ACCEPTED).toStock(StockState.CONFIRMED).now(now).dueAfter(now)
                .acceptedAt(now).decidedAt(now).promisedReadyAt(order.acceptance().promisedReadyAt(now))
                .actor(STORE).reason(STORE_ACCEPT).actorUserId(actor)
                .build());
        if (!moved) {
            throw new IllegalStateException("Locked order not acceptable: orderId=" + order.id().getValue());
        }
        bookings.accepted(order, now);
        metrics.accepted(STORE);
        log.info("Order accepted: orderId={} merchantId={} storeId={} actor={} reason={}", order.id().getValue(),
                order.merchantId().getValue(), order.storeId().getValue(), STORE, STORE_ACCEPT);
    }
}
