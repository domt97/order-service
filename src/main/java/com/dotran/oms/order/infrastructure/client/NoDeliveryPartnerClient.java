package com.dotran.oms.order.infrastructure.client;

import com.dotran.oms.order.application.client.DeliveryPartnerClient;
import com.dotran.oms.order.application.command.checkout.PlaceCheckoutCmd;
import com.dotran.oms.order.application.dto.quote.StoreAddress;

import java.time.Duration;

/** No delivery partner is configured: no fee, and nothing is booked. */
public class NoDeliveryPartnerClient implements DeliveryPartnerClient {

    private static final String WHY = "no delivery partner configured";

    @Override
    public boolean configured() {
        return false;
    }

    @Override
    public Answer quote(StoreAddress pickUp, PlaceCheckoutCmd.Address dropOff, String currency, Duration timeLeft) {
        return new Unavailable(WHY);
    }

    @Override
    public BookingAnswer book(Booking booking, Duration timeLeft) {
        return new Failed(WHY);
    }
}
