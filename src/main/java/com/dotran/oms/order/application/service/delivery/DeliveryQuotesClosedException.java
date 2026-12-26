package com.dotran.oms.order.application.service.delivery;

/** {@code app.delivery-quotes.enabled} is off: 503 {@code CHECKOUT_NOT_OPEN}. */
public class DeliveryQuotesClosedException extends RuntimeException {

    public static final String CODE = "CHECKOUT_NOT_OPEN";

    public DeliveryQuotesClosedException() {
        super("Checkout is not open yet");
    }
}
