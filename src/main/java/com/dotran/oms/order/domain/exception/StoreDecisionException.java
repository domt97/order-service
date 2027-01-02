package com.dotran.oms.order.domain.exception;

import com.dotran.oms.core.exception.BusinessException;
import com.dotran.oms.order.domain.enums.PreparationCheck;
import com.dotran.oms.order.domain.enums.StoreDecisionCheck;

/**
 * A staff accept, reject or preparation step the order's state refuses (BR-ORD-06, BR-ORD-08), answered with 409 and one of these codes. The codes
 * are API: renaming one is a breaking change (service CLAUDE.md). The message is fixed text, never a value of the order.
 */
public class StoreDecisionException extends BusinessException {

    public static final String ACCEPT_WINDOW_CLOSED = "ACCEPT_WINDOW_CLOSED";
    public static final String ORDER_REJECTED = "ORDER_REJECTED";
    public static final String ORDER_ACCEPTED = "ORDER_ACCEPTED";
    public static final String ORDER_NOT_ACCEPTABLE = "ORDER_NOT_ACCEPTABLE";
    public static final String ORDER_NOT_REJECTABLE = "ORDER_NOT_REJECTABLE";
    public static final String ORDER_NOT_ACCEPTED = "ORDER_NOT_ACCEPTED";
    public static final String ORDER_CANCELLED = "ORDER_CANCELLED";

    private StoreDecisionException(String message, String code) {
        super(message, code);
    }

    /** The refusal of an accept; {@code check} must be a refusal (not APPLY or ALREADY_DONE). */
    public static StoreDecisionException accept(StoreDecisionCheck check) {
        return switch (check) {
            case WINDOW_CLOSED -> new StoreDecisionException("The accept window has closed", ACCEPT_WINDOW_CLOSED);
            case REJECTED_BY_STORE -> new StoreDecisionException("The order was rejected", ORDER_REJECTED);
            case NOT_ALLOWED -> new StoreDecisionException("The order cannot be accepted", ORDER_NOT_ACCEPTABLE);
            case APPLY, ALREADY_DONE, ACCEPTED -> throw new IllegalArgumentException("Not an accept refusal: " + check);
        };
    }

    /** The refusal of a reject; {@code check} must be a refusal (not APPLY or ALREADY_DONE). */
    public static StoreDecisionException reject(StoreDecisionCheck check) {
        return switch (check) {
            case WINDOW_CLOSED -> new StoreDecisionException("The order was rejected after the accept window closed",
                    ACCEPT_WINDOW_CLOSED);
            case ACCEPTED -> new StoreDecisionException("The order was accepted", ORDER_ACCEPTED);
            case NOT_ALLOWED -> new StoreDecisionException("The order cannot be rejected", ORDER_NOT_REJECTABLE);
            case APPLY, ALREADY_DONE, REJECTED_BY_STORE ->
                    throw new IllegalArgumentException("Not a reject refusal: " + check);
        };
    }

    /** The refusal of "Preparing" or "Ready"; {@code check} must be a refusal (not APPLY or ALREADY_DONE). */
    public static StoreDecisionException preparation(PreparationCheck check) {
        return switch (check) {
            case NOT_ACCEPTED -> new StoreDecisionException("The order is not accepted", ORDER_NOT_ACCEPTED);
            case REJECTED -> new StoreDecisionException("The order was rejected", ORDER_REJECTED);
            case CANCELLED -> new StoreDecisionException("The order was cancelled", ORDER_CANCELLED);
            case APPLY, ALREADY_DONE -> throw new IllegalArgumentException("Not a refusal: " + check);
        };
    }
}
