package com.dotran.oms.order.domain.enums;

/**
 * A merchant member's role (BR-MER-07..10, owned by stores-service): the OWNER covers every store of the merchant; a
 * MANAGER or STAFF member only the stores it holds. What each role may do in order-service: BR-USR-03.
 */
public enum MemberRole {
    OWNER, MANAGER, STAFF
}
