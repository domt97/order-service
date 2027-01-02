package com.dotran.oms.order.application.client;

import com.dotran.oms.core.domain.id.OrderId;
import com.dotran.oms.order.application.command.checkout.PlaceCheckoutCmd;
import com.dotran.oms.order.application.dto.quote.StoreAddress;
import com.dotran.oms.order.domain.valueobject.DeliveryFee;
import com.dotran.oms.order.domain.valueobject.DeliverySnapshot;

import java.math.BigDecimal;
import java.time.Duration;

/** The delivery partner (BR-FUL-01: a mock for now). Never throws: every failure is an answer. */
public interface DeliveryPartnerClient {

    /** False when no partner is configured: then nothing is booked. */
    boolean configured();

    /**
     * @param pickUp   the store's address, null when it has none
     * @param dropOff  the customer's address (BR-ORD-15: never logged)
     * @param currency the store's currency: a fee comes in it or not at all
     * @param timeLeft no call may last longer
     */
    Answer quote(StoreAddress pickUp, PlaceCheckoutCmd.Address dropOff, String currency, Duration timeLeft);

    /**
     * Books the delivery of one order (BR-FUL-03). The order id is the idempotency key: the same booking sent again, after a
     * crash or an answer that got lost, is one booking. No call may last longer than {@code timeLeft}.
     */
    BookingAnswer book(Booking booking, Duration timeLeft);

    sealed interface Answer {
    }

    record Fee(DeliveryFee fee) implements Answer {
    }

    /** The partner does not deliver there, or has no fee in this currency. {@code why} carries no address. */
    record Unavailable(String why) implements Answer {
    }

    /** {@code dropOff} is personal data (BR-ORD-15): never logged, redacted in {@code toString}. */
    record Booking(OrderId orderId, String orderNumber, DeliverySnapshot dropOff, BigDecimal cashAmount, String currency) {

        @Override
        public String toString() {
            return "Booking[orderId=" + orderId.getValue() + "]";
        }
    }

    sealed interface BookingAnswer {
    }

    /** {@code partnerRef}: the partner's own number, at most 100 characters and no NUL (Postgres refuses it), null
     * without one. */
    record Booked(String partnerRef) implements BookingAnswer {
    }

    /** Never, for this order. {@code why} is logged: it carries no personal data. */
    record Refused(String why) implements BookingAnswer {
    }

    /** Not reached, or no clear answer: try again. {@code why} is logged: it carries no personal data. */
    record Failed(String why) implements BookingAnswer {
    }
}
