package com.dotran.oms.order.infrastructure.rest.mapper;

import com.dotran.oms.order.application.dto.checkout.CheckoutOutcome;
import com.dotran.oms.order.infrastructure.rest.dto.response.CheckoutOutcomeResponse;
import org.springframework.stereotype.Component;

@Component
public class CheckoutOutcomeRestMapper {

    public CheckoutOutcomeResponse toResponse(CheckoutOutcome o) {
        return new CheckoutOutcomeResponse(o.status().name(), o.checkoutId().getValue(),
                o.orders().stream().map(p -> new CheckoutOutcomeResponse.PlacedOrder(p.orderId(), p.merchantId(),
                        p.storeId(), p.orderNumber())).toList(),
                o.reasons().stream().map(r -> new CheckoutOutcomeResponse.Reason(r.storeId(), r.sku(),
                        r.code().name(), r.deliveryFee() == null ? null : new CheckoutOutcomeResponse.Fee(
                                r.deliveryFee().amount(), r.deliveryFee().currency()))).toList());
    }
}
