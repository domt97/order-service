package com.dotran.oms.order.domain.enums;

/** What a {@link DeliveryReportType} does to an order. */
public enum DeliveryReportCheck {
    /** It moves the order on. */
    APPLY,
    /** The order is there already: nothing changes. */
    REPEATED,
    /** "Picked up" after the end: only the time is kept, so that nobody thinks the goods are still in the store. */
    LATE_PICK_UP,
    /** {@link DeliveryProblem#CONTRADICTING_REPORT}. */
    CONTRADICTING,
    /** {@link DeliveryProblem#REPORT_AFTER_CANCEL}. */
    AFTER_CANCEL
}
