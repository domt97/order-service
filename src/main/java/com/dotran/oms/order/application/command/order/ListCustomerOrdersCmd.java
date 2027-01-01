package com.dotran.oms.order.application.command.order;

import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.order.application.dto.order.CustomerOrderCursor;

import java.util.Objects;

/** One page of the customer's own orders ({@code after} null for the first page). {@code pageSize} 1..20. */
public record ListCustomerOrdersCmd(CustomerId customerId, int pageSize, CustomerOrderCursor after) {

    /** An order can have 100 lines, and the list carries them. */
    public static final int MAX_PAGE_SIZE = 20;

    public ListCustomerOrdersCmd {
        Objects.requireNonNull(customerId, "customerId");
        if (pageSize < 1 || pageSize > MAX_PAGE_SIZE) {
            throw new IllegalArgumentException("pageSize must be 1.." + MAX_PAGE_SIZE);
        }
    }
}
