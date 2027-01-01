package com.dotran.oms.order.domain.enums;

/**
 * Why a placed order was cancelled: inventory could not confirm its stock (BR-ORD-16), or its customer cancelled it
 * before the store accepted (BR-ORD-09). Fixed codes, no free text. Codes are API and in the V12 CHECK.
 */
public enum CancelReason {
    STOCK_NOT_CONFIRMED, CUSTOMER_CANCELLED
}
