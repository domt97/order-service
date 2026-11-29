package com.dotran.oms.order.application.dto.order;

import java.time.Instant;
import java.util.List;

/** One page of a list; {@code next} is null on the last page. {@code serverTime} lets the client count down deadlines. */
public record StoreOrderPage(List<StoreOrderView> items, StoreOrderCursor next, Instant serverTime) {

    public StoreOrderPage {
        items = List.copyOf(items);
    }
}
