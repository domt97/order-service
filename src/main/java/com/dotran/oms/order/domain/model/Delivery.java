package com.dotran.oms.order.domain.model;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.OrderId;
import com.dotran.oms.order.domain.enums.DeliveryProblem;
import com.dotran.oms.order.domain.enums.DeliveryState;

import java.math.BigDecimal;
import java.util.Objects;

/** The delivery of an accepted order, as far as a partner's report needs it. {@code cashCollected} is null until reported. */
public record Delivery(OrderId orderId, MerchantId merchantId, DeliveryState state, BigDecimal cashAmount, String currency,
                       BigDecimal cashCollected, DeliveryProblem problem) {

    public Delivery {
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(merchantId, "merchantId");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(cashAmount, "cashAmount");
        Objects.requireNonNull(currency, "currency");
    }
}
