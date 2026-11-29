package com.dotran.oms.order.domain.enums;

import java.util.Arrays;
import java.util.Optional;

/**
 * Why an order the store saw was rejected (BR-ORD-06, decision Q-B): the four codes staff choose from, or
 * {@link #ACCEPT_TIMEOUT} when nobody answered within the window (BR-ORD-08). Fixed codes only, no free text (no PII).
 */
public enum StoreRejectReason {
    OUT_OF_STOCK, TOO_BUSY, STORE_CLOSING, OTHER, ACCEPT_TIMEOUT;

    /** True for the codes staff may send; ACCEPT_TIMEOUT is set only by the deadline job. */
    public boolean byStaff() {
        return this != ACCEPT_TIMEOUT;
    }

    /** The staff code with this exact name, or empty (an unknown code, or ACCEPT_TIMEOUT). */
    public static Optional<StoreRejectReason> staffCode(String code) {
        return Arrays.stream(values()).filter(r -> r.byStaff() && r.name().equals(code)).findFirst();
    }
}
