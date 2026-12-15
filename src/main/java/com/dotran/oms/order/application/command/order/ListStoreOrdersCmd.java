package com.dotran.oms.order.application.command.order;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.order.application.dto.order.StoreOrderCursor;
import com.dotran.oms.order.application.dto.order.StoreOrderList;

import java.util.Objects;

/**
 * One page of a store's orders in one list ({@code after} null for the first page). {@code pageSize} 1..50; a cursor
 * must come from the same list. {@code actor} is the signed-in user (the store-access guard).
 */
public record ListStoreOrdersCmd(MerchantId merchantId, StoreId storeId, StoreOrderList list, int pageSize,
                                 StoreOrderCursor after, UserId actor) {

    public static final int MAX_PAGE_SIZE = 50;

    public ListStoreOrdersCmd {
        Objects.requireNonNull(merchantId, "merchantId");
        Objects.requireNonNull(storeId, "storeId");
        Objects.requireNonNull(list, "list");
        Objects.requireNonNull(actor, "actor");
        if (pageSize < 1 || pageSize > MAX_PAGE_SIZE) {
            throw new IllegalArgumentException("pageSize must be 1.." + MAX_PAGE_SIZE);
        }
        if (after != null && after.list() != list) {
            throw new IllegalArgumentException("cursor of another list");
        }
    }
}
