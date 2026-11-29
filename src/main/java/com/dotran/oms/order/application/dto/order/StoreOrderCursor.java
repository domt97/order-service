package com.dotran.oms.order.application.dto.order;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Where the next page of a list starts: the last row's sort key ({@code accept_due_at} for PLACED, {@code decided_at}
 * otherwise) and id. Opaque to callers; the REST layer encodes it.
 */
public record StoreOrderCursor(StoreOrderList list, Instant sortKey, UUID id) {

    public StoreOrderCursor {
        Objects.requireNonNull(list, "list");
        Objects.requireNonNull(sortKey, "sortKey");
        Objects.requireNonNull(id, "id");
    }

    /** The cursor after {@code view} in {@code list}. */
    public static StoreOrderCursor after(StoreOrderList list, StoreOrderView view) {
        return new StoreOrderCursor(list, list == StoreOrderList.PLACED ? view.acceptDueAt() : view.decidedAt(),
                view.id());
    }
}
