package com.dotran.oms.order.application.usecase.order;

import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.core.domain.id.OrderId;
import com.dotran.oms.order.application.dto.order.CustomerOrderView;

/** One placed order of the customer, with where it goes. Missing, never placed or another customer's: NotFoundException. */
public interface GetCustomerOrderUseCase {

    CustomerOrderView get(CustomerId customerId, OrderId orderId);
}
