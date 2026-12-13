package com.dotran.oms.order.application.metrics;

/** Outbound port for the store-access guard's metrics ({@code order.access.denied}). No tags: never an id or a user. */
public interface StoreAccessMetrics {

    /** A store-order call refused because the caller's access does not cover the store (answered 404). */
    void denied();
}
