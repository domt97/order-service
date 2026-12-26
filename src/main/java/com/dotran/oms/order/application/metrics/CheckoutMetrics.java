package com.dotran.oms.order.application.metrics;

/** Outbound port for the checkout keys' metrics ({@code order.checkout.expired}). No tags: never an id. */
public interface CheckoutMetrics {

    /** A key newly stored as EXPIRED: it had no stored outcome when cart-service gave up on it. */
    void expired();
}
