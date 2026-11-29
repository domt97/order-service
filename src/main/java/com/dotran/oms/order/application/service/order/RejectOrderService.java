package com.dotran.oms.order.application.service.order;

import com.dotran.oms.core.annotation.UseCase;
import com.dotran.oms.core.exception.NotFoundException;
import com.dotran.oms.core.exception.ValidationException;
import com.dotran.oms.order.application.command.order.StoreOrderRef;
import com.dotran.oms.order.application.dto.order.StoreOrderView;
import com.dotran.oms.order.application.repository.OrderRepository;
import com.dotran.oms.order.application.repository.StoreOrderViewRepository;
import com.dotran.oms.order.application.repository.TransactionTimeoutRepository;
import com.dotran.oms.order.application.usecase.order.RejectOrderUseCase;
import com.dotran.oms.order.domain.enums.StoreDecisionCheck;
import com.dotran.oms.order.domain.enums.StoreRejectReason;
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
import static com.dotran.oms.order.application.service.order.OrderDecisionTransactions.STORE_REJECTED;

/**
 * Staff reject (BR-ORD-06, BR-ORD-08): the code is checked first, then decided on the order row locked by merchant and
 * store, then {@link OrderDecisionTransactions#reject} (the job's path too). Not guarded by the deadline: a reject
 * after it but before the job releases the stock the same way and keeps the staff code.
 */
@UseCase
@RequiredArgsConstructor
@Slf4j
public class RejectOrderService implements RejectOrderUseCase {

    static final String BAD_REASON = "reason must be one of OUT_OF_STOCK, TOO_BUSY, STORE_CLOSING, OTHER";

    private final OrderRepository orders;
    private final StoreOrderViewRepository views;
    private final TransactionTimeoutRepository timeouts;
    private final OrderDecisionTransactions decisions;
    private final Clock clock;

    @Override
    @Transactional(timeout = REST_TIMEOUT_SECONDS)
    public StoreOrderView reject(StoreOrderRef ref, String reasonCode) {
        StoreRejectReason reason = StoreRejectReason.staffCode(reasonCode)
                .orElseThrow(() -> new ValidationException(BAD_REASON));
        timeouts.applyLocal(LOCK_TIMEOUT, STATEMENT_TIMEOUT);
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS); // as Postgres stores it
        Order order = orders.lockVisible(ref.orderId(), ref.merchantId(), ref.storeId())
                .orElseThrow(() -> new NotFoundException(StoreOrderQueryService.NOT_FOUND));
        StoreDecisionCheck check = order.rejectCheck();
        switch (check) {
            case APPLY -> decisions.reject(order, STORE, reason, STORE_REJECTED, now);
            case ALREADY_DONE -> log.info("Reject repeated: orderId={}", order.id().getValue());
            default -> throw StoreDecisionException.reject(check);
        }
        return views.find(ref).orElseThrow(() -> new IllegalStateException("Rejected order not readable: orderId="
                + order.id().getValue()));
    }
}
