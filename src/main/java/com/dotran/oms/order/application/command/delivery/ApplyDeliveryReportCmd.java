package com.dotran.oms.order.application.command.delivery;

import com.dotran.oms.core.domain.id.OrderId;
import com.dotran.oms.order.domain.enums.DeliveryReportType;

import java.math.BigDecimal;
import java.util.Objects;

/** {@code cashCollected}, in the order's currency: with DELIVERED always, otherwise never. */
public record ApplyDeliveryReportCmd(OrderId orderId, DeliveryReportType type, BigDecimal cashCollected) {

    public ApplyDeliveryReportCmd {
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(type, "type");
        if ((type == DeliveryReportType.DELIVERED) != (cashCollected != null)
                || cashCollected != null && cashCollected.signum() < 0) {
            throw new IllegalArgumentException("DELIVERED names the collected cash (0 or more), the other reports none");
        }
    }
}
