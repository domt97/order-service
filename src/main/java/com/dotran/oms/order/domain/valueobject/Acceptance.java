package com.dotran.oms.order.domain.valueobject;

import com.dotran.oms.order.domain.enums.StoreRejectReason;

import java.time.Duration;
import java.time.Instant;

/**
 * The store's side of an order (BR-ORD-08, BR-STO-05, BR-STO-08). {@code autoAccept} and {@code preparationMinutes} are
 * copied from the store's order-quote at placement (decision Q-D): a setting changed later does not apply to this order.
 * The other fields are set as the order moves:
 * <ul>
 *   <li>{@code acceptDueAt}: when the stock was confirmed + the window (BR-ORD-16), for a store without auto-accept;</li>
 *   <li>{@code acceptedAt} and {@code promisedReadyAt} (accepted + preparation time, null without one);</li>
 *   <li>{@code decidedAt}: when the store (or the system for it) accepted or rejected an order it could see;</li>
 *   <li>{@code rejectReason}: set with a store-visible reject only.</li>
 * </ul>
 */
public record Acceptance(boolean autoAccept, Integer preparationMinutes, Instant acceptDueAt, Instant acceptedAt,
                         Instant promisedReadyAt, Instant decidedAt, StoreRejectReason rejectReason) {

    public Acceptance {
        if (preparationMinutes != null && preparationMinutes <= 0) {
            throw new IllegalArgumentException("preparationMinutes must be positive");
        }
    }

    /** The placement snapshot; a missing or non-positive preparation time is stored as none (stores-service may hold one). */
    public static Acceptance snapshot(boolean autoAccept, Integer preparationMinutes) {
        Integer minutes = preparationMinutes == null || preparationMinutes <= 0 ? null : preparationMinutes;
        return new Acceptance(autoAccept, minutes, null, null, null, null, null);
    }

    /** A store that accepts by hand and has no preparation time. */
    public static Acceptance manual() {
        return snapshot(false, null);
    }

    /** accepted + preparation time (BR-STO-08), or null when the store has none. */
    public Instant promisedReadyAt(Instant acceptedAt) {
        return preparationMinutes == null ? null : acceptedAt.plus(Duration.ofMinutes(preparationMinutes));
    }
}
