package com.dotran.oms.order.application.usecase.order;

import com.dotran.oms.order.application.command.order.StoreOrderRef;
import com.dotran.oms.order.application.dto.order.StoreOrderView;

/**
 * Staff reject an order waiting for the store with a fixed code (BR-ORD-06, decision Q-B): its stock is released and
 * its daily slot given back. Also allowed after the deadline, until the job has rejected it. A staff-rejected order is
 * answered as rejected again (the stored code stays); an unknown code is ValidationException; a refusal
 * StoreDecisionException; an order the store cannot see NotFoundException.
 */
public interface RejectOrderUseCase {

    StoreOrderView reject(StoreOrderRef ref, String reasonCode);
}
