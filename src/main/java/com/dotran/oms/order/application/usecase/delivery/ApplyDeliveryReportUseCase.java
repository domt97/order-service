package com.dotran.oms.order.application.usecase.delivery;

import com.dotran.oms.order.application.command.delivery.ApplyDeliveryReportCmd;

/**
 * What the delivery partner tells about one order (BR-FUL-03). Repeating a report changes nothing. A report that fits no
 * state of the order, or an order that was never booked, is kept or logged for somebody to look at and is no error for the
 * caller: sending it again would not help.
 */
public interface ApplyDeliveryReportUseCase {

    void apply(ApplyDeliveryReportCmd cmd);
}
