package com.dotran.oms.order.application.command.checkout;

import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.order.common.id.CartId;

/** The key of a checkout that got no answer (by-key/expire, ADR 0007). */
public record ExpireCheckoutCmd(CustomerId customerId, CartId cartId, long cartVersion) {
}
