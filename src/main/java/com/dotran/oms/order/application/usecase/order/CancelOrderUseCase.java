package com.dotran.oms.order.application.usecase.order;

import com.dotran.oms.order.application.command.order.CancelOrderCmd;
import com.dotran.oms.order.application.dto.order.CustomerOrderView;

/**
 * The customer cancels an order the store has not accepted (BR-ORD-09). A cancelled one is answered again with nothing
 * written. CustomerCancelException when it is too late or another user is signed in; NotFoundException as for the read.
 */
public interface CancelOrderUseCase {

    CustomerOrderView cancel(CancelOrderCmd cmd);
}
