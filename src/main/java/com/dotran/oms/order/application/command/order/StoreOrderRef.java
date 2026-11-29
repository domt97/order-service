package com.dotran.oms.order.application.command.order;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.OrderId;
import com.dotran.oms.core.domain.id.StoreId;

import java.util.Objects;

/** One order as the store's staff address it: every read and write filters by all three (system rule 4). */
public record StoreOrderRef(MerchantId merchantId, StoreId storeId, OrderId orderId) {

    public StoreOrderRef {
        Objects.requireNonNull(merchantId, "merchantId");
        Objects.requireNonNull(storeId, "storeId");
        Objects.requireNonNull(orderId, "orderId");
    }
}
