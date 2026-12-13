package com.dotran.oms.order.application.service.order;

import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.order.application.service.access.StoreAccessGuard;
import com.dotran.oms.core.annotation.UseCase;
import com.dotran.oms.core.exception.NotFoundException;
import com.dotran.oms.order.application.command.order.ListStoreOrdersCmd;
import com.dotran.oms.order.application.command.order.StoreOrderRef;
import com.dotran.oms.order.application.dto.order.StoreOrderCursor;
import com.dotran.oms.order.application.dto.order.StoreOrderPage;
import com.dotran.oms.order.application.dto.order.StoreOrderView;
import com.dotran.oms.order.application.repository.StoreOrderViewRepository;
import com.dotran.oms.order.application.repository.TransactionTimeoutRepository;
import com.dotran.oms.order.application.usecase.order.GetStoreOrderUseCase;
import com.dotran.oms.order.application.usecase.order.ListStoreOrdersUseCase;
import lombok.RequiredArgsConstructor;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.List;

import static com.dotran.oms.order.application.service.order.OrderDecisionTransactions.LOCK_TIMEOUT;
import static com.dotran.oms.order.application.service.order.OrderDecisionTransactions.REST_TIMEOUT_SECONDS;
import static com.dotran.oms.order.application.service.order.OrderDecisionTransactions.STATEMENT_TIMEOUT;

/**
 * The store's reads (BR-ORD-08): one read-only transaction each, lock 2 s, statement 3 s, transaction 5 s. The caller's
 * store access is checked first ({@link StoreAccessGuard}, 404).
 */
@UseCase
@RequiredArgsConstructor
public class StoreOrderQueryService implements ListStoreOrdersUseCase, GetStoreOrderUseCase {

    /** The one 404 message of the store-order endpoints: no order, or no access to the store (T6). */
    public static final String NOT_FOUND = "Order not found";

    private final StoreOrderViewRepository views;
    private final TransactionTimeoutRepository timeouts;
    private final StoreAccessGuard guard;
    private final Clock clock;

    @Override
    @Transactional(readOnly = true, timeout = REST_TIMEOUT_SECONDS)
    public StoreOrderPage list(ListStoreOrdersCmd cmd) {
        timeouts.applyLocal(LOCK_TIMEOUT, STATEMENT_TIMEOUT);
        guard.require(cmd.actor(), cmd.merchantId(), cmd.storeId());
        List<StoreOrderView> rows = views.list(cmd.merchantId(), cmd.storeId(), cmd.list(), cmd.after(),
                cmd.pageSize() + 1);
        boolean more = rows.size() > cmd.pageSize();
        List<StoreOrderView> items = more ? rows.subList(0, cmd.pageSize()) : rows;
        StoreOrderCursor next = more ? StoreOrderCursor.after(cmd.list(), items.get(items.size() - 1)) : null;
        return new StoreOrderPage(items, next, clock.instant());
    }

    @Override
    @Transactional(readOnly = true, timeout = REST_TIMEOUT_SECONDS)
    public StoreOrderView get(StoreOrderRef ref, UserId actor) {
        timeouts.applyLocal(LOCK_TIMEOUT, STATEMENT_TIMEOUT);
        guard.require(actor, ref.merchantId(), ref.storeId());
        return views.find(ref).orElseThrow(() -> new NotFoundException(NOT_FOUND));
    }
}
