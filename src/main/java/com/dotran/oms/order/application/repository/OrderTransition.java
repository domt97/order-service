package com.dotran.oms.order.application.repository;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.OrderId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.order.common.id.CheckoutId;
import com.dotran.oms.order.domain.enums.CancelReason;
import com.dotran.oms.order.domain.enums.OrderStatus;
import com.dotran.oms.order.domain.enums.StockState;
import com.dotran.oms.order.domain.enums.StoreRejectReason;
import com.dotran.oms.order.domain.valueobject.RejectionReason;
import lombok.Builder;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * A guarded change of one order: from (status, stock state) to (status, stock state), scoped by order, merchant and
 * checkout. The optional fields are written only when set. Entering CONFIRM_SENT or RELEASE_SENT needs
 * {@code stockDueAt} and resets the attempts; entering any other stock state clears the due time. A status-only change
 * (stock state kept) keeps the stored due time and attempts and passes none.
 * <p>
 * Two optional guards narrow the match: {@code storeId} (the store of a staff decision) and {@code dueAfter} (only an
 * order whose accept deadline is after this instant matches). The acceptance fields ({@code acceptDueAt} …
 * {@code rejectReason}) are written only when set, like the others. {@code cancelledAt} and {@code cancelReason} go together
 * and only with a move to CANCELLED. {@code pickedUpAt} is kept only the first time. {@code endedAt} belongs to every end
 * of an order the store could see: its lists sort by it. {@code actorUserId} (the IdP subject of the staff
 * member behind a STORE decision, ADR 0008) goes to the history row; only a STORE transition may carry one. A STORE
 * transition without one is still accepted here (rows written before identity existed, a rolling deploy): the staff
 * writers require it themselves.
 */
@Builder
public record OrderTransition(OrderId orderId, MerchantId merchantId, CheckoutId checkoutId,
                              OrderStatus fromStatus, StockState fromStock, OrderStatus toStatus, StockState toStock,
                              Instant now, Instant stockDueAt, Integer orderSeq, String orderNumber, Instant placedAt,
                              Instant confirmedAt, List<RejectionReason> reserveRejection, Instant reserveExpiresAt,
                              Boolean releaseRestock, String releaseReason, Instant acceptDueAt, Instant acceptedAt,
                              Instant promisedReadyAt, Instant decidedAt, StoreRejectReason rejectReason,
                              StoreId storeId, Instant dueAfter, Instant cancelledAt, CancelReason cancelReason,
                              Instant preparingAt, Instant readyAt, Instant pickedUpAt, Instant endedAt,
                              String actor, String reason,
                              UserId actorUserId) {

    public OrderTransition {
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(merchantId, "merchantId");
        Objects.requireNonNull(checkoutId, "checkoutId");
        Objects.requireNonNull(fromStatus, "fromStatus");
        Objects.requireNonNull(fromStock, "fromStock");
        Objects.requireNonNull(toStatus, "toStatus");
        Objects.requireNonNull(toStock, "toStock");
        Objects.requireNonNull(now, "now");
        if (fromStock != toStock && !fromStock.canMoveTo(toStock)) {
            throw new IllegalArgumentException("Stock state " + fromStock + " cannot move to " + toStock);
        }
        if (fromStock == toStock) {
            // The stock state stays: its due time and attempts are kept as stored (a status-only change).
            if (stockDueAt != null) {
                throw new IllegalArgumentException("A status-only change keeps the stored due time; pass none");
            }
        } else if (toStock.requiresDueTime() != (stockDueAt != null)) {
            throw new IllegalArgumentException(toStock + (toStock.requiresDueTime() ? " needs" : " must not have")
                    + " a due time");
        }
        if (releaseReason != null && releaseReason.length() > 50) {
            throw new IllegalArgumentException("releaseReason longer than 50");
        }
        if ((cancelledAt == null) != (cancelReason == null) || (cancelledAt != null && toStatus != OrderStatus.CANCELLED)) {
            throw new IllegalArgumentException("cancelledAt and cancelReason go together, and only to CANCELLED");
        }
        actor = actor == null ? "SYSTEM" : actor;
        if (actorUserId != null && !"STORE".equals(actor)) {
            throw new IllegalArgumentException("Only a STORE transition names a user");
        }
        reserveRejection = reserveRejection == null ? null : List.copyOf(reserveRejection);
    }

    /**
     * The builder for a decision on an order the store can see (staff accept or reject, the deadline job): always
     * guarded by the order's store, so a decision never matches another store's row even if the caller's lock read did.
     */
    public static OrderTransitionBuilder storeDecision(StoreId storeId) {
        return builder().storeId(Objects.requireNonNull(storeId, "storeId"));
    }
}
