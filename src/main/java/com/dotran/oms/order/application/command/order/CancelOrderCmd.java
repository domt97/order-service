package com.dotran.oms.order.application.command.order;

import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.core.domain.id.OrderId;

import java.util.Objects;

/** {@code expectedUser} is the customer the page shows; {@code customerId} the one signed in. */
public record CancelOrderCmd(CustomerId customerId, CustomerId expectedUser, OrderId orderId) {

    public CancelOrderCmd {
        Objects.requireNonNull(customerId, "customerId");
        Objects.requireNonNull(expectedUser, "expectedUser");
        Objects.requireNonNull(orderId, "orderId");
    }
}
