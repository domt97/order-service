package com.dotran.oms.order.application.service.order;

import com.dotran.oms.core.annotation.UseCase;
import com.dotran.oms.core.exception.NotFoundException;
import com.dotran.oms.order.application.command.order.CancelOrderCmd;
import com.dotran.oms.order.application.dto.order.CustomerOrderView;
import com.dotran.oms.order.application.repository.CustomerOrderViewRepository;
import com.dotran.oms.order.application.repository.OrderRepository;
import com.dotran.oms.order.application.repository.TransactionTimeoutRepository;
import com.dotran.oms.order.application.usecase.order.CancelOrderUseCase;
import com.dotran.oms.order.domain.enums.CustomerCancelCheck;
import com.dotran.oms.order.domain.exception.CustomerCancelException;
import com.dotran.oms.order.domain.model.Order;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.temporal.ChronoUnit;

import static com.dotran.oms.order.application.service.order.OrderDecisionTransactions.LOCK_TIMEOUT;
import static com.dotran.oms.order.application.service.order.OrderDecisionTransactions.REST_TIMEOUT_SECONDS;
import static com.dotran.oms.order.application.service.order.OrderDecisionTransactions.STATEMENT_TIMEOUT;

/**
 * The customer's cancel (BR-ORD-09), decided on the order row locked by id and customer. The same lock serialises it with
 * the store's accept and reject, the deadline job and inventory's replies: exactly one of them finds the order PLACED.
 */
@UseCase
@RequiredArgsConstructor
@Slf4j
public class CancelOrderService implements CancelOrderUseCase {

    private final OrderRepository orders;
    private final CustomerOrderViewRepository views;
    private final TransactionTimeoutRepository timeouts;
    private final OrderDecisionTransactions decisions;
    private final Clock clock;

    @Override
    @Transactional(timeout = REST_TIMEOUT_SECONDS)
    public CustomerOrderView cancel(CancelOrderCmd cmd) {
        if (!cmd.expectedUser().equals(cmd.customerId())) {
            throw CustomerCancelException.signedInUserChanged();
        }
        timeouts.applyLocal(LOCK_TIMEOUT, STATEMENT_TIMEOUT);
        Order order = orders.lockPlaced(cmd.orderId(), cmd.customerId())
                .orElseThrow(() -> new NotFoundException(StoreOrderQueryService.NOT_FOUND));
        CustomerCancelCheck check = order.cancelCheck();
        switch (check) {
            case APPLY -> decisions.cancel(order, clock.instant().truncatedTo(ChronoUnit.MICROS)); // as Postgres stores it
            case ALREADY_DONE -> log.info("Cancel repeated: orderId={}", order.id().getValue());
            default -> throw CustomerCancelException.refused(check);
        }
        return views.find(cmd.customerId(), cmd.orderId()).orElseThrow(() -> new IllegalStateException(
                "Cancelled order not readable: orderId=" + order.id().getValue()));
    }
}
