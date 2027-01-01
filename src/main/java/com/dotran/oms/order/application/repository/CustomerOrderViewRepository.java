package com.dotran.oms.order.application.repository;

import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.core.domain.id.OrderId;
import com.dotran.oms.order.application.dto.order.CustomerOrderCursor;
import com.dotran.oms.order.application.dto.order.CustomerOrderView;

import java.util.List;
import java.util.Optional;

/**
 * The customer's read side: only the customer's own orders, and only placed ones ({@code placed_at IS NOT NULL}): one that
 * is still being checked or was refused belongs to its checkout. Runs in the caller's transaction.
 */
public interface CustomerOrderViewRepository {

    /** With the delivery data. Empty when missing, another customer's or never placed. */
    Optional<CustomerOrderView> find(CustomerId customerId, OrderId orderId);

    /** Up to {@code limit} orders after {@code after} (null: from the newest), newest first, without delivery data. */
    List<CustomerOrderView> list(CustomerId customerId, CustomerOrderCursor after, int limit);
}
