package com.dotran.oms.order.application.usecase.order;

import com.dotran.oms.order.application.command.order.ListCustomerOrdersCmd;
import com.dotran.oms.order.application.dto.order.CustomerOrderPage;

/** The customer's own placed orders, newest first, one page at a time. */
public interface ListCustomerOrdersUseCase {

    CustomerOrderPage list(ListCustomerOrdersCmd cmd);
}
