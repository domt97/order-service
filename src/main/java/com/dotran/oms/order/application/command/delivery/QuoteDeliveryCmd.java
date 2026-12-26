package com.dotran.oms.order.application.command.delivery;

import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.order.application.command.checkout.PlaceCheckoutCmd;

import java.util.List;
import java.util.UUID;

/**
 * What delivery to this address costs from each store. Address and stores as the client sent them: anything may be null
 * or wrong until {@code QuoteDeliveryValidator} passed. The address prints redacted (BR-ORD-15).
 */
public record QuoteDeliveryCmd(CustomerId customerId, PlaceCheckoutCmd.Address address, List<Store> stores) {

    public record Store(UUID merchantId, UUID storeId) {
    }
}
