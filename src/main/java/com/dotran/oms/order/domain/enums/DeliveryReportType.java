package com.dotran.oms.order.domain.enums;

/** What the delivery partner tells about an order (BR-FUL-03). */
public enum DeliveryReportType {
    /** The driver has the goods. Counts also without the store's "Ready". */
    PICKED_UP,
    /** The customer has them and paid. */
    DELIVERED,
    /** Not delivered, before or after the driver had the goods. */
    FAILED
}
