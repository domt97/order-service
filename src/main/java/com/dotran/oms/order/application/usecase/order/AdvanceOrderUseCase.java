package com.dotran.oms.order.application.usecase.order;

import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.order.application.command.order.StoreOrderRef;
import com.dotran.oms.order.application.dto.order.StoreOrderView;
import com.dotran.oms.order.domain.enums.PreparationStep;

/**
 * Staff say that an accepted order is being prepared, or ready for the driver (BR-ORD-06). A step that is done, or behind the
 * order, is answered with the order as it is; a refusal throws StoreDecisionException; an order the store cannot see, or a
 * store {@code actor} may not act for, NotFoundException.
 */
public interface AdvanceOrderUseCase {

    StoreOrderView advance(StoreOrderRef ref, PreparationStep step, UserId actor);
}
