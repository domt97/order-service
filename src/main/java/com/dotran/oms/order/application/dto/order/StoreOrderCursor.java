package com.dotran.oms.order.application.dto.order;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Where the next page of a list starts: the last row's sort key (see {@link #after}) and id. Opaque to callers; the REST layer encodes it.
 */
public record StoreOrderCursor(StoreOrderList list, Instant sortKey, UUID id) {

    public StoreOrderCursor {
        Objects.requireNonNull(list, "list");
        Objects.requireNonNull(sortKey, "sortKey");
        Objects.requireNonNull(id, "id");
    }

    /** The cursor after {@code view} in {@code list}. */
    public static StoreOrderCursor after(StoreOrderList list, StoreOrderView view) {
        Instant sortKey = switch (list) {
            case PLACED -> view.acceptDueAt();
            case OPEN -> view.acceptedAt();
            case ENDED -> view.endedAt();
            case ACCEPTED, REJECTED -> view.decidedAt();
        };
        return new StoreOrderCursor(list, sortKey, view.id());
    }
}
