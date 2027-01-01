package com.dotran.oms.order.domain.exception;

import com.dotran.oms.core.exception.BusinessException;
import com.dotran.oms.order.domain.enums.CustomerCancelCheck;

/**
 * A customer's cancel that is refused (BR-ORD-09), answered with 409 and one of these codes. The codes are API: renaming
 * one is a breaking change (service CLAUDE.md). The message is fixed text, never a value of the order.
 */
public class CustomerCancelException extends BusinessException {

    public static final String ORDER_ACCEPTED = "ORDER_ACCEPTED";
    public static final String ORDER_REJECTED = "ORDER_REJECTED";
    /** The page shows another user's orders than the one signed in now. The same code as cart- and customer-service. */
    public static final String SIGNED_IN_USER_CHANGED = "SIGNED_IN_USER_CHANGED";

    private CustomerCancelException(String message, String code) {
        super(message, code);
    }

    /** The refusal of a cancel; {@code check} must be a refusal (not APPLY or ALREADY_DONE). */
    public static CustomerCancelException refused(CustomerCancelCheck check) {
        return switch (check) {
            case ACCEPTED -> new CustomerCancelException("The store has accepted the order", ORDER_ACCEPTED);
            case REJECTED -> new CustomerCancelException("The order was rejected", ORDER_REJECTED);
            case APPLY, ALREADY_DONE -> throw new IllegalArgumentException("Not a cancel refusal: " + check);
        };
    }

    public static CustomerCancelException signedInUserChanged() {
        return new CustomerCancelException("Another user is signed in, reload the page", SIGNED_IN_USER_CHANGED);
    }
}
