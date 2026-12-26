package com.dotran.oms.order.application.dto.checkout;

import com.dotran.oms.order.common.id.CheckoutId;
import com.dotran.oms.order.domain.enums.CheckoutStatus;
import com.dotran.oms.order.domain.valueobject.RejectionReason;

import java.util.List;
import java.util.UUID;

/**
 * What a checkout key is decided as. {@code orders} only for PLACED, {@code reasons} only for REJECTED, STALE and
 * EXPIRED, both empty while PENDING (the only status that can still change).
 */
public record CheckoutOutcome(CheckoutStatus status, CheckoutId checkoutId, List<PlacedOrder> orders,
                              List<RejectionReason> reasons) {

    public CheckoutOutcome {
        orders = List.copyOf(orders);
        reasons = List.copyOf(reasons);
    }

    /** As in {@code CheckoutPlaced}: no prices, no personal data. */
    public record PlacedOrder(UUID orderId, UUID merchantId, UUID storeId, String orderNumber) {
    }
}
