package com.dotran.oms.order.application.dto.order;

import com.dotran.oms.core.domain.id.CustomerId;

import java.time.Instant;
import java.util.List;

/** One page of a customer's orders; {@code next} is null on the last page. */
public record CustomerOrderPage(CustomerId customerId, List<CustomerOrderView> items, CustomerOrderCursor next,
                                Instant serverTime) {

    public CustomerOrderPage {
        items = List.copyOf(items);
    }
}
