package com.dotran.oms.order.application.dto.order;

import com.dotran.oms.order.domain.enums.OrderStatus;
import com.dotran.oms.order.domain.enums.StoreRejectReason;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * An order as its store sees it: read by its own query, which selects no delivery column (decision Q-E, BR-ORD-15).
 * {@code decidedAt} is the decided lists' sort key.
 */
public record StoreOrderView(UUID id, String orderNumber, OrderStatus status, Instant placedAt, Instant confirmedAt,
                             Instant acceptDueAt, Instant acceptedAt, Instant promisedReadyAt, Instant decidedAt,
                             StoreRejectReason rejectReason, String currency, BigDecimal itemsTotal,
                             BigDecimal deliveryFee, List<Line> lines) {

    public StoreOrderView {
        lines = List.copyOf(lines);
    }

    public record Line(String sku, String productName, String skuName, int quantity, BigDecimal unitPrice,
                       BigDecimal lineTotal) {
    }
}
