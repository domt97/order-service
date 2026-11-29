package com.dotran.oms.order.domain.enums;

/**
 * What a staff accept or reject of an order the store can see would do (BR-ORD-08). {@link #APPLY} changes the order;
 * {@link #ALREADY_DONE} is the same decision repeated (answered as success, nothing written); the rest are refusals.
 */
public enum StoreDecisionCheck {
    /** The order waits for the store: the decision applies. */
    APPLY,
    /** The order already has this decision (a repeat, a double click). */
    ALREADY_DONE,
    /** The window closed: the deadline passed, or the order was rejected for ACCEPT_TIMEOUT. */
    WINDOW_CLOSED,
    /** Accept of an order staff rejected. */
    REJECTED_BY_STORE,
    /** Reject of an accepted order (cancel after acceptance is a later feature). */
    ACCEPTED,
    /** Any other state; not reachable while only accept and reject exist. */
    NOT_ALLOWED
}
