package com.dotran.oms.order.application.dto.order;

/**
 * The lists a store sees (BR-ORD-08). Only orders whose stock was confirmed are in any of them.
 * <ul>
 *   <li>{@link #PLACED}: waiting for the store (PLACED/CONFIRMED), soonest deadline first;</li>
 *   <li>{@link #ACCEPTED}, {@link #REJECTED}: decided while the store could see them, latest first.</li>
 * </ul>
 * CANCELLED comes with the cancel feature (decision Q-A).
 */
public enum StoreOrderList {
    PLACED, ACCEPTED, REJECTED
}
