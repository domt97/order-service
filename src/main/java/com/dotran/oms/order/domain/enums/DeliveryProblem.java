package com.dotran.oms.order.domain.enums;

/** A partner's report that fits no state of the order: the order stays as it is and somebody has to look at it. */
public enum DeliveryProblem {
    /** "Delivered" after "failed", or the other way round: the first one counted. */
    CONTRADICTING_REPORT,
    /** Any report on an order that was cancelled. */
    REPORT_AFTER_CANCEL
}
