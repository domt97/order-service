package com.dotran.oms.order.application.service.delivery;

/** Too many delivery quote requests in progress on this instance: 503 {@code DELIVERY_QUOTES_BUSY}. Nothing was asked or written. */
public class DeliveryQuotesBusyException extends RuntimeException {

    public static final String CODE = "DELIVERY_QUOTES_BUSY";

    public DeliveryQuotesBusyException() {
        super("Busy, try again");
    }
}
