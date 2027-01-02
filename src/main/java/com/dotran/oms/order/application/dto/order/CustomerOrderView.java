package com.dotran.oms.order.application.dto.order;

import com.dotran.oms.order.domain.enums.OrderStatus;
import com.dotran.oms.order.domain.valueobject.DeliverySnapshot;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * An order as its customer sees it (BR-FUL-02, BR-ORD-16), from the moment it was placed. {@code customerId} tells the
 * caller whose order it is. {@code reason} is why it was rejected or cancelled: a code of {@code StoreRejectReason} or
 * {@code CancelReason}, null otherwise. {@code storeName} and {@code deliveryFee} are null on orders from before both were
 * kept (V11), {@code cancelledAt} also on one cancelled by an older instance. {@code readyAt} and {@code pickedUpAt} are null
 * when nobody reported them, {@code endedAt} also when the order ended before its store could see it. {@code delivery} is read
 * for one order only, null in a list.
 */
public record CustomerOrderView(UUID id, UUID customerId, UUID checkoutId, UUID merchantId, UUID storeId, String storeName,
                                String orderNumber, OrderStatus status, String reason, Instant placedAt,
                                Instant acceptDueAt, Instant acceptedAt, Instant promisedReadyAt, Instant readyAt,
                                Instant pickedUpAt, Instant cancelledAt, Instant endedAt,
                                String currency, BigDecimal itemsTotal, BigDecimal deliveryFee, DeliverySnapshot delivery,
                                List<Line> lines) {

    public CustomerOrderView {
        lines = List.copyOf(lines);
    }

    /** Items and delivery: what the customer pays the driver. Null when the order has no stored fee. */
    public BigDecimal total() {
        return deliveryFee == null ? null : itemsTotal.add(deliveryFee);
    }

    /** The customer may cancel until the store accepted (BR-ORD-09); the cancel itself decides on the locked order. */
    public boolean canCancel() {
        return status == OrderStatus.PLACED;
    }

    public record Line(String sku, String productName, String skuName, int quantity, BigDecimal unitPrice,
                       BigDecimal lineTotal, String note) {

        /** The note may hold personal data (BR-CRT-09): never in a log line. */
        @Override
        public String toString() {
            return "Line[sku=" + sku + ", productName=" + productName + ", skuName=" + skuName
                    + ", quantity=" + quantity + ", unitPrice=" + unitPrice + ", lineTotal=" + lineTotal + ", note="
                    + (note == null ? null : "[redacted]") + "]";
        }
    }
}
