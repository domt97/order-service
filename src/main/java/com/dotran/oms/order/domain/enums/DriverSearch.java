package com.dotran.oms.order.domain.enums;

/** What the store reads when no driver was found for an order that waits for one. */
public enum DriverSearch {
    /** Not booked after several tries; it is tried again. */
    SEARCHING,
    /** The partner refused for good: only a cancel helps. */
    REFUSED
}
