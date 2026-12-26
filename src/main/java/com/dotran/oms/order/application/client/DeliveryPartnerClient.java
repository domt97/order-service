package com.dotran.oms.order.application.client;

import com.dotran.oms.order.application.command.checkout.PlaceCheckoutCmd;
import com.dotran.oms.order.application.dto.quote.StoreAddress;
import com.dotran.oms.order.domain.valueobject.DeliveryFee;

import java.time.Duration;

/** The delivery partner (BR-FUL-01: a mock for now). Never throws: every failure is an {@link Answer}. */
public interface DeliveryPartnerClient {

    /**
     * @param pickUp   the store's address, null when it has none
     * @param dropOff  the customer's address (BR-ORD-15: never logged)
     * @param currency the store's currency: a fee comes in it or not at all
     * @param timeLeft no call may last longer
     */
    Answer quote(StoreAddress pickUp, PlaceCheckoutCmd.Address dropOff, String currency, Duration timeLeft);

    sealed interface Answer {
    }

    record Fee(DeliveryFee fee) implements Answer {
    }

    /** The partner does not deliver there, or has no fee in this currency. {@code why} carries no address. */
    record Unavailable(String why) implements Answer {
    }
}
