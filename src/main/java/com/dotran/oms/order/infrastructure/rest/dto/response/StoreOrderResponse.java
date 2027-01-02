package com.dotran.oms.order.infrastructure.rest.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** An order as its store sees it. No customer or delivery data (decision Q-E, BR-ORD-15). */
public record StoreOrderResponse(
        UUID id,
        String orderNumber,
        @Schema(allowableValues = {"PLACED", "ACCEPTED", "PREPARING", "READY", "DELIVERING", "DELIVERED",
                "COMPLETED", "DELIVERY_FAILED", "REJECTED", "CANCELLED"}) String status,
        Instant placedAt,
        @Schema(description = "When the stock was confirmed: the order became visible to the store") Instant confirmedAt,
        @Schema(description = "Accept before this; null for an auto-accepted order, kept after a decision")
        Instant acceptDueAt,
        Instant acceptedAt,
        @Schema(description = "acceptedAt + the store's preparation time; null without one") Instant promisedReadyAt,
        @Schema(description = "When staff said so; null when the step was skipped") Instant preparingAt,
        Instant readyAt,
        @Schema(description = "When the driver took the goods, if the partner said so") Instant pickedUpAt,
        @Schema(description = "Rejected, cancelled, delivered or not delivered") Instant endedAt,
        @Schema(allowableValues = {"OUT_OF_STOCK", "TOO_BUSY", "STORE_CLOSING", "OTHER", "ACCEPT_TIMEOUT"})
        String rejectReason,
        @Schema(description = "Why it was cancelled", allowableValues = {"CUSTOMER_CANCELLED"})
        String cancelReason,
        String currency,
        BigDecimal itemsTotal,
        @Schema(description = "What the customer pays for the delivery, on top of itemsTotal; null on an order from before fees were kept") BigDecimal deliveryFee,
        @Schema(description = "While the order waits for its driver: SEARCHING = not found after several tries, it is tried "
                + "again; REFUSED = the partner does not take the order, nobody tries again. Else null",
                allowableValues = {"SEARCHING", "REFUSED"}) String driver,
        List<Line> lines) {

    public record Line(String sku, String productName, String skuName, int quantity, BigDecimal unitPrice,
                       BigDecimal lineTotal,
                       @Schema(description = "The shopper's note on this item, up to 100 characters, or null")
                       String note) {

        /** The note may hold personal data (BR-CRT-09): Spring MVC prints a response at DEBUG. */
        @Override
        public String toString() {
            return "Line[sku=" + sku + ", productName=" + productName + ", skuName=" + skuName
                    + ", quantity=" + quantity + ", unitPrice=" + unitPrice + ", lineTotal=" + lineTotal + ", note="
                    + (note == null ? null : "[redacted]") + "]";
        }
    }
}
