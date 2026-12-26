package com.dotran.oms.order.domain.enums;

/** What a store's delivery quote ended in. The two unavailable ones are codes of the API: renaming one is BREAKING. */
public enum DeliveryQuoteOutcome {
    QUOTED,
    /** Final: not this merchant's store, no fee in its currency, or the partner does not deliver there. */
    DELIVERY_UNAVAILABLE,
    /** stores-service did not answer in time: asking again may work. */
    STORE_UNAVAILABLE
}
