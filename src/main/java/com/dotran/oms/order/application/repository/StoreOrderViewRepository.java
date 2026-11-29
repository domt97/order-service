package com.dotran.oms.order.application.repository;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.order.application.command.order.StoreOrderRef;
import com.dotran.oms.order.application.dto.order.StoreOrderCursor;
import com.dotran.oms.order.application.dto.order.StoreOrderList;
import com.dotran.oms.order.application.dto.order.StoreOrderView;

import java.util.List;
import java.util.Optional;

/**
 * The store's read side (BR-ORD-08): orders by merchant and store, and only once their stock was confirmed
 * ({@code confirmed_at IS NOT NULL}). No delivery column is read (decision Q-E). Runs in the caller's transaction.
 */
public interface StoreOrderViewRepository {

    /** Empty when missing, of another merchant or store, or never confirmed. */
    Optional<StoreOrderView> find(StoreOrderRef ref);

    /** Up to {@code limit} orders of {@code list} after {@code after} (null: from the start), in the list's order. */
    List<StoreOrderView> list(MerchantId merchantId, StoreId storeId, StoreOrderList list, StoreOrderCursor after,
                              int limit);
}
