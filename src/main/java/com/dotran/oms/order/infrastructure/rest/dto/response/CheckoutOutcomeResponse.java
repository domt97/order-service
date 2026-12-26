package com.dotran.oms.order.infrastructure.rest.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * What a checkout key is decided as: {@code orders} as in {@code CheckoutPlaced}, {@code reasons} as in
 * {@code CheckoutRejected}; both lists are always there. Only PENDING is not final.
 */
public record CheckoutOutcomeResponse(String status, UUID checkoutId, List<PlacedOrder> orders, List<Reason> reasons) {

    public record PlacedOrder(UUID orderId, UUID merchantId, UUID storeId, String orderNumber) {
    }

    public record Reason(@JsonInclude(JsonInclude.Include.NON_NULL) UUID storeId,
                         @JsonInclude(JsonInclude.Include.NON_NULL) String sku,
                         String code,
                         @JsonInclude(JsonInclude.Include.NON_NULL) Fee deliveryFee) {
    }

    /** The store's current fee, only for {@code DELIVERY_FEE_CHANGED} (BR-PRC-03). */
    public record Fee(BigDecimal amount, String currency) {
    }
}
