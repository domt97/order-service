package com.dotran.oms.order.application.usecase.order;

import com.dotran.oms.order.application.command.order.StoreOrderRef;
import com.dotran.oms.order.application.dto.order.StoreOrderView;

/**
 * Staff accept an order waiting for the store, before its deadline (BR-ORD-08). An accepted order is answered as
 * accepted again (a repeat); a refusal throws StoreDecisionException; an order the store cannot see NotFoundException.
 */
public interface AcceptOrderUseCase {

    StoreOrderView accept(StoreOrderRef ref);
}
