package com.dotran.oms.order.domain.model;

import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.core.domain.id.EventId;
import com.dotran.oms.order.common.id.CartId;
import com.dotran.oms.order.common.id.CheckoutId;
import com.dotran.oms.order.domain.enums.CheckoutStatus;
import com.dotran.oms.order.domain.enums.RejectionCode;
import com.dotran.oms.order.domain.valueobject.RejectionReason;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * The outcome stored under a checkout key (cart id + cart version, BR-ORD-05). Customer-owned (system rule 4). The
 * content hash decides whether a later command with the same key is the same checkout. A PENDING checkout (placement
 * started, waiting for inventory's replies) carries {@code reserveDueAt}: the reserve-timeout job decides it then.
 * An EXPIRED checkout was stored without its command (by-key/expire): it has no content hash and no causation id.
 */
public record Checkout(CheckoutId id, CustomerId customerId, CartId cartId, long cartVersion, CheckoutStatus status,
                       String contentHash, List<RejectionReason> reasons, EventId causationId, Instant requestedAt,
                       Instant createdAt, Instant reserveDueAt, Instant placedAt, Instant updatedAt) {

    public Checkout {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(customerId, "customerId");
        Objects.requireNonNull(cartId, "cartId");
        Objects.requireNonNull(status, "status");
        if (status != CheckoutStatus.EXPIRED) {
            Objects.requireNonNull(contentHash, "contentHash");
            Objects.requireNonNull(causationId, "causationId");
        }
        reasons = reasons == null ? null : List.copyOf(reasons);
        if (isRejectedOutcome(status) && (reasons == null || reasons.isEmpty())) {
            throw new IllegalArgumentException(status + " checkout needs at least one reason");
        }
        if (status == CheckoutStatus.PENDING && reserveDueAt == null) {
            throw new IllegalArgumentException("A PENDING checkout needs reserveDueAt");
        }
    }

    /** Placement started: PENDING until every store's reserve is answered or {@code reserveDueAt} passes (D3). */
    public static Checkout pending(CustomerId customerId, CartId cartId, long cartVersion, String contentHash,
                                   EventId causationId, Instant requestedAt, Instant now, Instant reserveDueAt) {
        return new Checkout(CheckoutId.newId(), customerId, cartId, cartVersion, CheckoutStatus.PENDING, contentHash,
                null, causationId, requestedAt, now, reserveDueAt, null, now);
    }

    /** A new rejected (REJECTED or STALE) outcome with a random id. */
    public static Checkout rejected(CheckoutStatus status, CustomerId customerId, CartId cartId, long cartVersion,
                                    String contentHash, List<RejectionReason> reasons, EventId causationId,
                                    Instant requestedAt, Instant now) {
        if (status != CheckoutStatus.REJECTED && status != CheckoutStatus.STALE) {
            throw new IllegalArgumentException("Not a rejected status: " + status);
        }
        return new Checkout(CheckoutId.newId(), customerId, cartId, cartVersion, status, contentHash,
                RejectionReason.normalise(reasons), causationId, requestedAt, now, null, null, now);
    }

    /** The key is given up without a stored outcome: whatever command comes later is answered EXPIRED (ADR 0007). */
    public static Checkout expired(CustomerId customerId, CartId cartId, long cartVersion, Instant now) {
        return new Checkout(CheckoutId.newId(), customerId, cartId, cartVersion, CheckoutStatus.EXPIRED, null,
                List.of(RejectionReason.checkout(RejectionCode.EXPIRED)), null, null, now, null, null, now);
    }

    /** REJECTED, STALE and EXPIRED answer every copy of the command with their stored reasons. */
    public boolean answersWithRejection() {
        return isRejectedOutcome(status);
    }

    public boolean isPlaced() {
        return status == CheckoutStatus.PLACED;
    }

    /**
     * Whether this row answers a command with this content hash (BR-ORD-05). An EXPIRED key answers every command: it
     * never saw a content to compare with.
     */
    public boolean answers(String hash) {
        return status == CheckoutStatus.EXPIRED || contentHash.equals(hash);
    }

    private static boolean isRejectedOutcome(CheckoutStatus status) {
        return status == CheckoutStatus.REJECTED || status == CheckoutStatus.STALE || status == CheckoutStatus.EXPIRED;
    }
}
