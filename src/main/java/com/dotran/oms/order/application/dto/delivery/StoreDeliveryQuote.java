package com.dotran.oms.order.application.dto.delivery;

import com.dotran.oms.order.domain.enums.DeliveryQuoteOutcome;
import com.dotran.oms.order.domain.valueobject.DeliveryFee;

import java.util.UUID;

/** One store's answer: QUOTED with its id and fee, or another outcome with neither. */
public record StoreDeliveryQuote(UUID storeId, DeliveryQuoteOutcome outcome, UUID quoteId, DeliveryFee fee) {

    public static StoreDeliveryQuote quoted(UUID storeId, UUID quoteId, DeliveryFee fee) {
        return new StoreDeliveryQuote(storeId, DeliveryQuoteOutcome.QUOTED, quoteId, fee);
    }

    public static StoreDeliveryQuote unavailable(UUID storeId, DeliveryQuoteOutcome outcome) {
        return new StoreDeliveryQuote(storeId, outcome, null, null);
    }
}
