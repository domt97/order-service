package com.dotran.oms.order.infrastructure.client;

import com.dotran.oms.order.application.client.DeliveryPartnerClient;
import com.dotran.oms.order.application.command.checkout.PlaceCheckoutCmd;
import com.dotran.oms.order.application.dto.quote.StoreAddress;
import com.dotran.oms.order.domain.valueobject.DeliveryFee;
import lombok.RequiredArgsConstructor;

import java.math.BigDecimal;
import java.time.Duration;

/**
 * The mock partner (BR-FUL-01): it delivers everywhere for one flat fee per currency and takes every booking, unless its
 * settings say otherwise. Calls nobody and keeps nothing: what it reports is read from the orders ({@link MockDeliveryJob}).
 */
@RequiredArgsConstructor
public class MockDeliveryPartnerClient implements DeliveryPartnerClient {

    private final MockDeliveryProperties properties;

    @Override
    public boolean configured() {
        return true;
    }

    @Override
    public Answer quote(StoreAddress pickUp, PlaceCheckoutCmd.Address dropOff, String currency, Duration timeLeft) {
        if (!properties.available()) {
            return new Unavailable("the mock partner is switched off");
        }
        BigDecimal fee = properties.fees().get(currency);
        return fee == null ? new Unavailable("no fee for " + currency) : new Fee(new DeliveryFee(fee, currency));
    }

    @Override
    public BookingAnswer book(Booking booking, Duration timeLeft) {
        if (!properties.available()) {
            return new Failed("the mock partner is switched off");
        }
        return properties.refuse() ? new Refused("the mock partner refuses every booking")
                : new Booked("MOCK-" + booking.orderNumber());
    }
}
