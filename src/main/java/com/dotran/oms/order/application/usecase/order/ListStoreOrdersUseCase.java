package com.dotran.oms.order.application.usecase.order;

import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.order.application.command.order.ListStoreOrdersCmd;
import com.dotran.oms.order.application.dto.order.StoreOrderPage;

/**
 * A store's orders, one list and one page at a time (BR-ORD-08). A store the caller may not act for: NotFoundException.
 * An OWNER naming a store id its merchant does not have gets an empty page (order-service has no stores table).
 */
public interface ListStoreOrdersUseCase {

    StoreOrderPage list(ListStoreOrdersCmd cmd);
}
