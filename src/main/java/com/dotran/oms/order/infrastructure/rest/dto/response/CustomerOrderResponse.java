package com.dotran.oms.order.infrastructure.rest.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** An order as its customer sees it. {@code toString} shows no delivery data and no note: Spring MVC prints it at DEBUG. */
public record CustomerOrderResponse(
        UUID id,
        @Schema(description = "Whose order this is: drop the answer when it is not the signed-in customer") UUID customerId,
        String orderNumber,
        @Schema(description = "The checkout it came from: one checkout can give several orders, one per store")
        UUID checkoutId,
        UUID merchantId,
        UUID storeId,
        @Schema(description = "As it was when the order was placed; null on an order from before it was kept")
        String storeName,
        @Schema(allowableValues = {"PLACED", "ACCEPTED", "PREPARING", "READY", "DELIVERING", "DELIVERED", "COMPLETED",
                "DELIVERY_FAILED", "REJECTED", "CANCELLED"}) String status,
        @Schema(description = "Why it was rejected or cancelled, else null: OUT_OF_STOCK, TOO_BUSY, STORE_CLOSING, OTHER "
                + "(the store), ACCEPT_TIMEOUT (the store did not answer), STOCK_NOT_CONFIRMED, CUSTOMER_CANCELLED. "
                + "Codes may be added") String reason,
        Instant placedAt,
        @Schema(description = "The store answers before this; null while the stock is being confirmed and for an "
                + "auto-accepted order") Instant acceptDueAt,
        Instant acceptedAt,
        @Schema(description = "acceptedAt + the store's preparation time; null without one") Instant promisedReadyAt,
        @Schema(description = "When the store said it is ready; null when it never did") Instant readyAt,
        @Schema(description = "When the driver took the goods, if the partner said so") Instant pickedUpAt,
        @Schema(description = "Can be null on a cancelled order") Instant cancelledAt,
        @Schema(description = "Rejected, cancelled, delivered or not delivered; null on an order that ended before its store "
                + "could see it: then cancelledAt") Instant endedAt,
        @Schema(description = "The store has not accepted yet: the customer may cancel") boolean canCancel,
        String currency,
        BigDecimal itemsTotal,
        @Schema(description = "Null on an order from before fees were kept") BigDecimal deliveryFee,
        @Schema(description = "itemsTotal + deliveryFee, paid in cash at the door; null without a stored fee")
        BigDecimal total,
        List<Line> lines,
        @Schema(description = "Only on a single order, never in the list") @JsonInclude(JsonInclude.Include.NON_NULL)
        Delivery delivery) {

    public record Line(String sku, String productName, String skuName, int quantity, BigDecimal unitPrice,
                       BigDecimal lineTotal,
                       @Schema(description = "The customer's note on this item, up to 100 characters, or null")
                       String note) {

        /** The note may hold personal data (BR-CRT-09). */
        @Override
        public String toString() {
            return "Line[sku=" + sku + ", productName=" + productName + ", skuName=" + skuName
                    + ", quantity=" + quantity + ", unitPrice=" + unitPrice + ", lineTotal=" + lineTotal + ", note="
                    + (note == null ? null : "[redacted]") + "]";
        }
    }

    /** What the customer typed at the checkout (BR-ORD-15). Personal data. */
    public record Delivery(String recipientName, String phone, String line1, String line2, String ward, String district,
                           String city, String postalCode, String country) {

        @Override
        public String toString() {
            return "Delivery[redacted]";
        }
    }
}
