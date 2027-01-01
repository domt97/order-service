package com.dotran.oms.order.domain.enums;

/** What a customer's cancel of a placed order would do (BR-ORD-09). */
public enum CustomerCancelCheck {
    /** The store has not accepted yet: the cancel applies. */
    APPLY,
    /** Cancelled before, by the customer or because its stock was not confirmed: answered as success, nothing written. */
    ALREADY_DONE,
    /** The store accepted, or the order is further on. */
    ACCEPTED,
    /** The store rejected it or did not answer in time. */
    REJECTED
}
