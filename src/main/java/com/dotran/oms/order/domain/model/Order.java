package com.dotran.oms.order.domain.model;

import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.OrderId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.order.common.id.CheckoutId;
import com.dotran.oms.order.domain.enums.CustomerCancelCheck;
import com.dotran.oms.order.domain.enums.DeliveryReportCheck;
import com.dotran.oms.order.domain.enums.DeliveryReportType;
import com.dotran.oms.order.domain.enums.OrderStatus;
import com.dotran.oms.order.domain.enums.PreparationCheck;
import com.dotran.oms.order.domain.enums.PreparationStep;
import com.dotran.oms.order.domain.enums.StockState;
import com.dotran.oms.order.domain.enums.StoreDecisionCheck;
import com.dotran.oms.order.domain.enums.StoreRejectReason;
import com.dotran.oms.order.domain.valueobject.Acceptance;
import com.dotran.oms.order.domain.valueobject.DeliveryFee;
import com.dotran.oms.order.domain.valueobject.DeliverySnapshot;
import com.dotran.oms.order.domain.valueobject.RejectionReason;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * One order per store of a checkout (BR-ORD-01, ADR 0007). Merchant-owned through {@code merchantId}; it also carries
 * the {@code customerId} of its checkout. {@code localDate} is the store's day at placement (D8): the daily cap and the
 * order number use it. The delivery fee is what the customer was shown (BR-PRC-03) and is not part of
 * {@code itemsTotal}: the total to pay is their sum. It and the store's name are null on orders from before both were kept
 * (V11). {@code acceptance} is the store's
 * side: the placement snapshot and the accept/reject fields (BR-ORD-08).
 */
public record Order(OrderId id, CheckoutId checkoutId, CustomerId customerId, MerchantId merchantId, StoreId storeId,
                    String storeCode, String storeName, LocalDate localDate, Integer orderSeq, String orderNumber, OrderStatus status,
                    StockState stockState, List<RejectionReason> reserveRejection, Instant reserveExpiresAt,
                    Instant stockDueAt, int stockAttempts, Boolean releaseRestock, String releaseReason,
                    String currency, BigDecimal itemsTotal, UUID deliveryQuoteId, BigDecimal deliveryFeeAmount,
                    String deliveryFeeCurrency, DeliverySnapshot delivery, List<OrderLine> lines, Instant placedAt,
                    Instant confirmedAt, Acceptance acceptance, Instant createdAt, Instant updatedAt) {

    /**
     * The one order in which daily counters are touched, by every transaction (no lock cycle, ADR 0007): the store id's
     * UUID text, which sorts as Postgres sorts uuid; {@code UUID.compareTo} compares signed longs and can differ.
     */
    public static final Comparator<Order> BY_STORE_ID = Comparator.comparing(o -> o.storeId().getValue().toString());

    public Order {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(checkoutId, "checkoutId");
        Objects.requireNonNull(customerId, "customerId");
        Objects.requireNonNull(merchantId, "merchantId");
        Objects.requireNonNull(storeId, "storeId");
        Objects.requireNonNull(storeCode, "storeCode");
        Objects.requireNonNull(localDate, "localDate");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(stockState, "stockState");
        Objects.requireNonNull(currency, "currency");
        Objects.requireNonNull(itemsTotal, "itemsTotal");
        Objects.requireNonNull(deliveryQuoteId, "deliveryQuoteId");
        Objects.requireNonNull(delivery, "delivery");
        Objects.requireNonNull(acceptance, "acceptance");
        lines = List.copyOf(lines);
        reserveRejection = reserveRejection == null ? null : List.copyOf(reserveRejection);
        if (lines.isEmpty()) {
            throw new IllegalArgumentException("An order needs at least one line");
        }
        if (stockState.requiresDueTime() && stockDueAt == null) {
            throw new IllegalArgumentException(stockState + " needs a due time");
        }
    }

    /**
     * A new order at placement: PENDING, ReserveStock sent; items total = sum of the line totals (BR-ORD-04).
     * {@code deliveryFee} is in the order's currency.
     */
    public static Order pending(CheckoutId checkoutId, CustomerId customerId, MerchantId merchantId, StoreId storeId,
                                String storeCode, String storeName, LocalDate localDate, String currency,
                                UUID deliveryQuoteId, DeliveryFee deliveryFee, DeliverySnapshot delivery,
                                List<OrderLine> lines, Acceptance acceptance, Instant now) {
        if (!deliveryFee.currency().equals(currency)) {
            throw new IllegalArgumentException("The delivery fee must be in the order's currency");
        }
        BigDecimal total = lines.stream().map(OrderLine::lineTotal).reduce(BigDecimal.ZERO, BigDecimal::add);
        return new Order(OrderId.newOrderId(), checkoutId, customerId, merchantId, storeId, storeCode, storeName, localDate, null,
                null, OrderStatus.PENDING, StockState.RESERVE_SENT, null, null, null, 0, null, null, currency, total,
                deliveryQuoteId, deliveryFee.amount(), deliveryFee.currency(), delivery, lines, null, null, acceptance,
                now, now);
    }

    /**
     * The store sees an order only once inventory confirmed its stock (BR-ORD-16): an order rejected at checkout,
     * or cancelled before or because of inventory's answer, never had a confirmation and stays invisible to the store.
     */
    public boolean visibleToStore() {
        return confirmedAt != null;
    }

    /** The order waits for the store's decision: placed, stock confirmed, not decided. */
    public boolean awaitingStore() {
        return status == OrderStatus.PLACED && stockState == StockState.CONFIRMED;
    }

    /** What a staff accept at {@code now} would do: allowed only strictly before the deadline (BR-ORD-08). */
    public StoreDecisionCheck acceptCheck(Instant now) {
        if (awaitingStore()) {
            Instant due = acceptance.acceptDueAt();
            return due != null && now.isBefore(due) ? StoreDecisionCheck.APPLY : StoreDecisionCheck.WINDOW_CLOSED;
        }
        if (status.accepted()) {
            return StoreDecisionCheck.ALREADY_DONE;
        }
        return rejectedCheck(StoreDecisionCheck.REJECTED_BY_STORE);
    }

    /**
     * What a staff reject would do. Not bound to the deadline: a reject after it and before the job is allowed, the
     * outcome (stock released) is the same and the staff reason is kept.
     */
    public StoreDecisionCheck rejectCheck() {
        if (awaitingStore()) {
            return StoreDecisionCheck.APPLY;
        }
        if (status.accepted()) {
            return StoreDecisionCheck.ACCEPTED;
        }
        return rejectedCheck(StoreDecisionCheck.ALREADY_DONE);
    }

    /**
     * What the customer's cancel would do (BR-ORD-09): allowed until the store accepted, also while the stock is being
     * confirmed, and after the deadline until the order is rejected for it. Only for a placed order.
     */
    public CustomerCancelCheck cancelCheck() {
        return switch (status) {
            case PLACED -> CustomerCancelCheck.APPLY;
            case CANCELLED -> CustomerCancelCheck.ALREADY_DONE;
            case REJECTED -> CustomerCancelCheck.REJECTED;
            case ACCEPTED, PREPARING, READY, DELIVERING, DELIVERED, COMPLETED, DELIVERY_FAILED -> CustomerCancelCheck.ACCEPTED;
            case PENDING -> throw new IllegalStateException("Never placed: orderId=" + id.getValue());
        };
    }

    /** What a step of the store's preparation would do (BR-ORD-06); READY also straight from ACCEPTED. */
    public PreparationCheck preparationCheck(PreparationStep step) {
        return switch (status) {
            case PLACED -> PreparationCheck.NOT_ACCEPTED;
            case ACCEPTED -> PreparationCheck.APPLY;
            case PREPARING -> step == PreparationStep.READY ? PreparationCheck.APPLY : PreparationCheck.ALREADY_DONE;
            case READY, DELIVERING, DELIVERED, COMPLETED, DELIVERY_FAILED -> PreparationCheck.ALREADY_DONE;
            case REJECTED -> PreparationCheck.REJECTED;
            case CANCELLED -> PreparationCheck.CANCELLED;
            case PENDING -> throw new IllegalStateException("Never placed: orderId=" + id.getValue());
        };
    }

    /** What a report of the delivery partner would do. An order that was never accepted has no delivery. */
    public DeliveryReportCheck reportCheck(DeliveryReportType report) {
        boolean pickUp = report == DeliveryReportType.PICKED_UP;
        return switch (status) {
            case ACCEPTED, PREPARING, READY -> DeliveryReportCheck.APPLY;
            case DELIVERING -> pickUp ? DeliveryReportCheck.REPEATED : DeliveryReportCheck.APPLY;
            case DELIVERED, COMPLETED -> pickUp ? DeliveryReportCheck.LATE_PICK_UP
                    : report == DeliveryReportType.DELIVERED ? DeliveryReportCheck.REPEATED : DeliveryReportCheck.CONTRADICTING;
            case DELIVERY_FAILED -> pickUp ? DeliveryReportCheck.LATE_PICK_UP
                    : report == DeliveryReportType.FAILED ? DeliveryReportCheck.REPEATED : DeliveryReportCheck.CONTRADICTING;
            case CANCELLED -> DeliveryReportCheck.AFTER_CANCEL;
            case PENDING, PLACED, REJECTED -> throw new IllegalStateException("Never accepted: orderId=" + id.getValue());
        };
    }

    private StoreDecisionCheck rejectedCheck(StoreDecisionCheck byStaff) {
        if (status != OrderStatus.REJECTED || acceptance.rejectReason() == null) {
            return StoreDecisionCheck.NOT_ALLOWED;
        }
        return acceptance.rejectReason() == StoreRejectReason.ACCEPT_TIMEOUT ? StoreDecisionCheck.WINDOW_CLOSED : byStaff;
    }
}
