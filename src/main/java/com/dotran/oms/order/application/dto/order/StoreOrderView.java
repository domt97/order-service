package com.dotran.oms.order.application.dto.order;

import com.dotran.oms.order.domain.enums.DriverSearch;
import com.dotran.oms.order.domain.enums.OrderStatus;
import com.dotran.oms.order.domain.enums.StoreRejectReason;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * An order as its store sees it: read by its own query, which selects no delivery column (decision Q-E, BR-ORD-15).
 * {@code decidedAt} and {@code endedAt} are sort keys of its lists ({@link StoreOrderCursor}).
 * {@code pickedUpAt} is null when the partner never reported it. {@code driver} tells that no driver was found, only while the
 * order waits for one; null otherwise.
 * {@code cancelReason} is a {@code CancelReason} code as stored: a newer instance may write one this one does not know. A line's {@code note} is what the shopper wrote for the store's
 * staff (BR-CRT-09), null without one.
 */
public record StoreOrderView(UUID id, String orderNumber, OrderStatus status, Instant placedAt, Instant confirmedAt,
                             Instant acceptDueAt, Instant acceptedAt, Instant promisedReadyAt, Instant decidedAt,
                             Instant preparingAt, Instant readyAt, Instant pickedUpAt, Instant endedAt,
                             StoreRejectReason rejectReason, String cancelReason, String currency, BigDecimal itemsTotal,
                             BigDecimal deliveryFee, DriverSearch driver, List<Line> lines) {

    public StoreOrderView {
        lines = List.copyOf(lines);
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
