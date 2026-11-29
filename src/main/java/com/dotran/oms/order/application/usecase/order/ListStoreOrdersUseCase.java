package com.dotran.oms.order.application.usecase.order;

import com.dotran.oms.order.application.command.order.ListStoreOrdersCmd;
import com.dotran.oms.order.application.dto.order.StoreOrderPage;

/** A store's orders, one list and one page at a time (BR-ORD-08). Another merchant's store pair gives an empty page. */
public interface ListStoreOrdersUseCase {

    StoreOrderPage list(ListStoreOrdersCmd cmd);
}
