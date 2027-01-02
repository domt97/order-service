package com.dotran.oms.order.domain.enums;

/**
 * Order statuses with third-party delivery, COD only (BR-ORD-06): the MVP never enters AWAITING_PAYMENT or EXPIRED, so
 * they are not listed. DELIVERING, DELIVERED, COMPLETED and DELIVERY_FAILED come with the delivery.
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
