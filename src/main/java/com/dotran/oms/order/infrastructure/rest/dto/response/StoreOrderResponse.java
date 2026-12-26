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
        @Schema(allowableValues = {"PLACED", "ACCEPTED", "REJECTED", "CANCELLED"}) String status,
        Instant placedAt,
        @Schema(description = "When the stock was confirmed: the order became visible to the store") Instant confirmedAt,
        @Schema(description = "Accept before this; null for an auto-accepted order, kept after a decision")
        Instant acceptDueAt,
        Instant acceptedAt,
        @Schema(description = "acceptedAt + the store's preparation time; null without one") Instant promisedReadyAt,
        @Schema(allowableValues = {"OUT_OF_STOCK", "TOO_BUSY", "STORE_CLOSING", "OTHER", "ACCEPT_TIMEOUT"})
        String rejectReason,
        String currency,
        BigDecimal itemsTotal,
        @Schema(description = "What the customer pays for the delivery, on top of itemsTotal; null on an order from before fees were kept") BigDecimal deliveryFee,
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
