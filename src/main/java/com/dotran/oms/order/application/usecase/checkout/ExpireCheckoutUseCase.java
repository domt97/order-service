package com.dotran.oms.order.application.usecase.checkout;

import com.dotran.oms.order.application.command.checkout.ExpireCheckoutCmd;
import com.dotran.oms.order.application.dto.checkout.CheckoutOutcome;

public interface ExpireCheckoutUseCase {

    /**
     * Ends the wait for a checkout (ADR 0007): the key's stored outcome, or, when it has none, EXPIRED, stored so that a
     * PlaceCheckout arriving later creates no order. Idempotent. A key of another customer is not found.
     */
    CheckoutOutcome expire(ExpireCheckoutCmd cmd);
}
