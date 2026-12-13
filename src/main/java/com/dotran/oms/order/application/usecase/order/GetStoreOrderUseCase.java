package com.dotran.oms.order.application.usecase.order;

import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.order.application.command.order.StoreOrderRef;
import com.dotran.oms.order.application.dto.order.StoreOrderView;

/**
 * One order of the store; NotFoundException when missing, another merchant's or store's, not confirmed yet, or of a
 * store {@code actor} may not act for.
 */
public interface GetStoreOrderUseCase {

    StoreOrderView get(StoreOrderRef ref, UserId actor);
}
