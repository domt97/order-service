package com.dotran.oms.order.domain.enums;

/** What a {@link PreparationStep} of an order the store can see would do; all but the first two are refusals. */
public enum PreparationCheck {
    APPLY,
    /** The order has done this step, or is further on: answered as success, nothing written. */
    ALREADY_DONE,
    /** It still waits for the store. */
    NOT_ACCEPTED,
    REJECTED,
    CANCELLED
}
