package com.dotran.oms.order.application.service.order;

import com.dotran.oms.core.annotation.UseCase;
import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.core.domain.id.OrderId;
import com.dotran.oms.core.exception.NotFoundException;
import com.dotran.oms.order.application.command.order.ListCustomerOrdersCmd;
import com.dotran.oms.order.application.dto.order.CustomerOrderCursor;
import com.dotran.oms.order.application.dto.order.CustomerOrderPage;
import com.dotran.oms.order.application.dto.order.CustomerOrderView;
import com.dotran.oms.order.application.repository.CustomerOrderViewRepository;
import com.dotran.oms.order.application.repository.TransactionTimeoutRepository;
import com.dotran.oms.order.application.usecase.order.GetCustomerOrderUseCase;
import com.dotran.oms.order.application.usecase.order.ListCustomerOrdersUseCase;
import lombok.RequiredArgsConstructor;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.List;

import static com.dotran.oms.order.application.service.order.OrderDecisionTransactions.LOCK_TIMEOUT;
import static com.dotran.oms.order.application.service.order.OrderDecisionTransactions.REST_TIMEOUT_SECONDS;
import static com.dotran.oms.order.application.service.order.OrderDecisionTransactions.STATEMENT_TIMEOUT;

/** The customer's reads: one read-only transaction each, lock 2 s, statement 3 s, transaction 5 s. */
@UseCase
@RequiredArgsConstructor
public class CustomerOrderQueryService implements ListCustomerOrdersUseCase, GetCustomerOrderUseCase {

    private final CustomerOrderViewRepository views;
    private final TransactionTimeoutRepository timeouts;
    private final Clock clock;

    @Override
    @Transactional(readOnly = true, timeout = REST_TIMEOUT_SECONDS)
    public CustomerOrderPage list(ListCustomerOrdersCmd cmd) {
        timeouts.applyLocal(LOCK_TIMEOUT, STATEMENT_TIMEOUT);
        List<CustomerOrderView> rows = views.list(cmd.customerId(), cmd.after(), cmd.pageSize() + 1);
        boolean more = rows.size() > cmd.pageSize();
        List<CustomerOrderView> items = more ? rows.subList(0, cmd.pageSize()) : rows;
        CustomerOrderCursor next = more ? CustomerOrderCursor.after(items.get(items.size() - 1)) : null;
        return new CustomerOrderPage(cmd.customerId(), items, next, clock.instant());
    }

    @Override
    @Transactional(readOnly = true, timeout = REST_TIMEOUT_SECONDS)
    public CustomerOrderView get(CustomerId customerId, OrderId orderId) {
        timeouts.applyLocal(LOCK_TIMEOUT, STATEMENT_TIMEOUT);
        return views.find(customerId, orderId)
                .orElseThrow(() -> new NotFoundException(StoreOrderQueryService.NOT_FOUND));
    }
}
