package com.dotran.oms.order.application.dto.order;

/**
 * The lists a store sees (BR-ORD-08). Only orders whose stock was confirmed are in any of them.
 * <ul>
 *   <li>{@link #PLACED}: waiting for the store (PLACED/CONFIRMED), soonest deadline first;</li>
 *   <li>{@link #OPEN}: accepted and not ended, the earliest accepted first;</li>
 *   <li>{@link #ENDED}: rejected, cancelled, delivered or not delivered, latest first;</li>
 *   <li>{@link #ACCEPTED}, {@link #REJECTED}: exactly this status, latest decision first. Kept for an oms-web that does not ask
 *   for the two above yet.</li>
 * </ul>
 */
public enum StoreOrderList {
    PLACED, OPEN, ENDED, ACCEPTED, REJECTED
}
