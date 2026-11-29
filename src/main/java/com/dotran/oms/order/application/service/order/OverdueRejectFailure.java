package com.dotran.oms.order.application.service.order;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.OrderId;

import java.util.Objects;

/**
 * The deadline job's reject of one locked order failed; thrown from inside the transaction so it rolls back, and names
 * the order so the run can exclude it. A failure that names no order (begin, commit, the scan) is never this
 * exception. The message holds ids only.
 */
public class OverdueRejectFailure extends RuntimeException {

    private final transient OrderId orderId;
    private final transient MerchantId merchantId;

    OverdueRejectFailure(OrderId orderId, MerchantId merchantId, Throwable cause) {
        super("Overdue reject failed: orderId=" + orderId.getValue(), cause);
        this.orderId = Objects.requireNonNull(orderId, "orderId");
        this.merchantId = Objects.requireNonNull(merchantId, "merchantId");
    }

    public OrderId orderId() {
        return orderId;
    }

    public MerchantId merchantId() {
        return merchantId;
    }
}
