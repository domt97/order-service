package com.dotran.oms.order.application.usecase.order;

import com.dotran.oms.order.application.command.order.StoreOrderRef;
import com.dotran.oms.order.application.dto.order.StoreOrderView;

/** One order of the store; NotFoundException when missing, another merchant's or store's, or not confirmed yet. */
public interface GetStoreOrderUseCase {

    StoreOrderView get(StoreOrderRef ref);
}
