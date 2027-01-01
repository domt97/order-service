package com.dotran.oms.order.application.dto.order;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Where the next page of a customer's orders starts: the last row's {@code placed_at} and id. Opaque to callers. */
public record CustomerOrderCursor(Instant placedAt, UUID id) {

    public CustomerOrderCursor {
        Objects.requireNonNull(placedAt, "placedAt");
        Objects.requireNonNull(id, "id");
    }

    public static CustomerOrderCursor after(CustomerOrderView view) {
        return new CustomerOrderCursor(view.placedAt(), view.id());
    }
}
