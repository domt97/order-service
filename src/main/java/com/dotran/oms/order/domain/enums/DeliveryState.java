package com.dotran.oms.order.domain.enums;

/** Where the booking of an order's delivery stands. The delivery itself is the order's status. */
public enum DeliveryState {
    /** To be booked, or a booking call is running. */
    BOOK_DUE,
    /** The partner has it, or had it. */
    BOOKED,
    /** The partner said no for good: the store is told to cancel. */
    BOOK_REFUSED,
    /** The store cancelled, and the partner may know the booking. This and the next two come with the store's cancel. */
    CANCEL_DUE,
    /** No driver comes. */
    CANCELLED,
    CANCEL_REFUSED
}
