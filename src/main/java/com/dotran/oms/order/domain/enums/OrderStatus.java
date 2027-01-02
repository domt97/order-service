package com.dotran.oms.order.domain.enums;

/**
 * Order statuses with third-party delivery, COD only (BR-ORD-06): the MVP never enters AWAITING_PAYMENT or EXPIRED, so
 * they are not listed. The partner's reports write DELIVERING, DELIVERED and DELIVERY_FAILED; COMPLETED comes with the
 * comparison of the cash.
 */
public enum OrderStatus {
    PENDING, PLACED, ACCEPTED, PREPARING, READY, DELIVERING, DELIVERED, COMPLETED,
    REJECTED, CANCELLED, DELIVERY_FAILED;

    /** The store accepted the order and nobody cancelled it, however far it has come since. */
    public boolean accepted() {
        return switch (this) {
            case ACCEPTED, PREPARING, READY, DELIVERING, DELIVERED, COMPLETED, DELIVERY_FAILED -> true;
            case PENDING, PLACED, REJECTED, CANCELLED -> false;
        };
    }
}
