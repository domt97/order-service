package com.dotran.oms.order.domain.enums;

/** ADR 0007. EXPIRED is written only by by-key/expire, for a key that has no stored outcome. */
public enum CheckoutStatus {
    PENDING, PLACED, REJECTED, STALE, EXPIRED
}
