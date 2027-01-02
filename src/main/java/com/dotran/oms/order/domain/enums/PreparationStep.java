package com.dotran.oms.order.domain.enums;

/** What a store tells about an order it accepted (BR-ORD-06). {@link #PREPARING} may be skipped. */
public enum PreparationStep {
    PREPARING(OrderStatus.PREPARING), READY(OrderStatus.READY);

    private final OrderStatus status;

    PreparationStep(OrderStatus status) {
        this.status = status;
    }

    /** The order's status once the step is done. */
    public OrderStatus status() {
        return status;
    }
}
