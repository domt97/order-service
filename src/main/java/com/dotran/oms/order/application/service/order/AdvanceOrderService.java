package com.dotran.oms.order.application.service.order;

import com.dotran.oms.core.annotation.UseCase;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.exception.NotFoundException;
import com.dotran.oms.order.application.command.order.StoreOrderRef;
import com.dotran.oms.order.application.dto.order.StoreOrderView;
import com.dotran.oms.order.application.repository.OrderRepository;
import com.dotran.oms.order.application.repository.OrderTransition;
import com.dotran.oms.order.application.repository.StoreOrderViewRepository;
import com.dotran.oms.order.application.repository.TransactionTimeoutRepository;
import com.dotran.oms.order.application.service.access.StoreAccessGuard;
import com.dotran.oms.order.application.usecase.order.AdvanceOrderUseCase;
import com.dotran.oms.order.domain.enums.PreparationCheck;
import com.dotran.oms.order.domain.enums.PreparationStep;
import com.dotran.oms.order.domain.exception.StoreDecisionException;
import com.dotran.oms.order.domain.model.Order;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;

import static com.dotran.oms.order.application.service.order.OrderDecisionTransactions.LOCK_TIMEOUT;
import static com.dotran.oms.order.application.service.order.OrderDecisionTransactions.REST_TIMEOUT_SECONDS;
import static com.dotran.oms.order.application.service.order.OrderDecisionTransactions.STATEMENT_TIMEOUT;
import static com.dotran.oms.order.application.service.order.OrderDecisionTransactions.STORE;

/**
 * "Preparing" and "Ready" (BR-ORD-06), decided on the order row locked by merchant and store, like an accept. Only the order
 * changes: nothing goes to inventory. The caller's store access is checked before the order row is locked
 * ({@link StoreAccessGuard}, 404); the history row names the caller.
 */
@UseCase
@RequiredArgsConstructor
@Slf4j
public class AdvanceOrderService implements AdvanceOrderUseCase {

    private final OrderRepository orders;
    private final StoreOrderViewRepository views;
    private final TransactionTimeoutRepository timeouts;
    private final StoreAccessGuard guard;
    private final Clock clock;

    @Override
    @Transactional(timeout = REST_TIMEOUT_SECONDS)
    public StoreOrderView advance(StoreOrderRef ref, PreparationStep step, UserId actor) {
        Objects.requireNonNull(actor, "actor");
        timeouts.applyLocal(LOCK_TIMEOUT, STATEMENT_TIMEOUT);
        guard.require(actor, ref.merchantId(), ref.storeId());
        Order order = orders.lockVisible(ref.orderId(), ref.merchantId(), ref.storeId())
                .orElseThrow(() -> new NotFoundException(StoreOrderQueryService.NOT_FOUND));
        PreparationCheck check = order.preparationCheck(step);
        switch (check) {
            case APPLY -> apply(order, step, actor);
            case ALREADY_DONE -> log.info("{} repeated: orderId={} status={}", step, order.id().getValue(), order.status());
            default -> throw StoreDecisionException.preparation(check);
        }
        return views.find(ref).orElseThrow(() -> new IllegalStateException("Changed order not readable: orderId="
                + order.id().getValue()));
    }

    private void apply(Order order, PreparationStep step, UserId actor) {
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS); // as Postgres stores it
        OrderTransition.OrderTransitionBuilder t = OrderTransition.storeDecision(order.storeId())
                .orderId(order.id()).merchantId(order.merchantId()).checkoutId(order.checkoutId())
                .fromStatus(order.status()).fromStock(order.stockState())
                .toStatus(step.status()).toStock(order.stockState()).now(now)
                .actor(STORE).reason("STORE_" + step.name()).actorUserId(actor);
        switch (step) {
            case PREPARING -> t.preparingAt(now);
            case READY -> t.readyAt(now);
        }
        if (!orders.transition(t.build())) {
            throw new IllegalStateException("Locked order left " + order.status() + ": orderId=" + order.id().getValue());
        }
        log.info("Order {}: orderId={} merchantId={} storeId={} actor={} from={}", step, order.id().getValue(),
                order.merchantId().getValue(), order.storeId().getValue(), STORE, order.status());
    }
}
