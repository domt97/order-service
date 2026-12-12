package com.dotran.oms.order.application.metrics;

/**
 * Outbound port for the metrics of the access projection (prefix {@code order.access.projection.}). Tags never carry an
 * id.
 */
public interface MemberProjectionMetrics {

    /** A snapshot was stored (counted after commit). */
    void applied();

    /** A snapshot was already stored or older (counted after commit). */
    void skipped();

    /** One failed delivery attempt of a {@code MerchantMemberChanged} record; kind TRANSIENT, CONNECTION or OTHER. */
    void failedAttempt(String kind);
}
