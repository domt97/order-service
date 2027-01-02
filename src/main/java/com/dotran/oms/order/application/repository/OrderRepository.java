package com.dotran.oms.order.application.repository;

import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.OrderId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.order.common.id.CheckoutId;
import com.dotran.oms.order.domain.enums.StockState;
import com.dotran.oms.order.domain.model.Order;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Orders and their lines. Merchant-owned: reads by id filter by merchant (and store), reads by checkout by customer
 * (system rule 4); the two re-send job reads are system-wide by design. Lines are read only with their order.
 * Writes run inside the caller's transaction.
 */
public interface OrderRepository {

    /** Inserts the orders, their lines and each order's first history row (→ PENDING). */
    void insertAll(List<Order> orders);

    /** The ids an inventory reply needs before it locks anything; empty for another merchant's or store's order. */
    Optional<OrderKey> findScoped(OrderId id, MerchantId merchantId, StoreId storeId);

    /**
     * The order a store's staff decide on, with its lines, locked FOR UPDATE (lock timeout applies): only by its
     * merchant and store, and only once its stock was confirmed. Empty otherwise. The result holds delivery data: never
     * log it or put it in an exception (BR-ORD-15).
     */
    Optional<Order> lockVisible(OrderId id, MerchantId merchantId, StoreId storeId);

    /**
     * An accepted order the delivery partner reports on, with its lines, locked FOR UPDATE. Empty for another merchant's.
     * Holds delivery data: never log it (BR-ORD-15).
     */
    Optional<Order> lock(OrderId id, MerchantId merchantId);

    /**
     * The customer's own order, locked FOR UPDATE, with its lines. Empty when missing, another customer's or never placed
     * ({@code placed_at} null).
     */
    Optional<Order> lockPlaced(OrderId id, CustomerId customerId);

    /** A checkout's orders with their lines, no lock, in id order. */
    List<Order> findByCheckout(CheckoutId checkoutId, CustomerId customerId);

    /** A checkout's orders with their lines, locked FOR UPDATE in id order. */
    List<Order> lockByCheckout(CheckoutId checkoutId, CustomerId customerId);

    /**
     * One guarded change of status and stock state: applies only while the order is still in {@code from}; false
     * (nothing written) otherwise. Writes a history row when the status changes.
     */
    boolean transition(OrderTransition transition);

    /**
     * System-wide job read: up to {@code limit} orders whose Confirm or Release is due, not in {@code excluded}, with
     * their lines, locked FOR UPDATE SKIP LOCKED.
     */
    List<Order> lockDueStockCommands(Instant now, int limit, Set<UUID> excluded);

    /**
     * System-wide deadline-job read: the order waiting for its store longest past its deadline
     * ({@code accept_due_at <= now}), not in {@code excluded}, with its lines, locked FOR UPDATE SKIP LOCKED; empty when
     * none is due. Holds delivery data: never log it (BR-ORD-15).
     */
    Optional<Order> lockNextOverdue(Instant now, Set<UUID> excluded);

    /** The earliest deadline of the orders waiting for their store (system-wide, for a gauge); empty when none waits. */
    Optional<Instant> earliestAcceptDue();

    /** One order again for the row-by-row re-send: still CONFIRM_SENT/RELEASE_SENT and due, SKIP LOCKED; else empty. */
    Optional<Order> relockDue(OrderId id, MerchantId merchantId, Instant now);

    /**
     * After a re-send or a failed one: attempts + 1 and the next due time {@code now + min(initial × 2^attempts, max)},
     * only while the order is CONFIRM_SENT or RELEASE_SENT. Empty when it is not (nothing written).
     */
    Optional<Rescheduled> reschedule(OrderId id, MerchantId merchantId, Instant now, Duration initial, Duration max);

    record OrderKey(OrderId orderId, CheckoutId checkoutId, CustomerId customerId) {
    }

    record Rescheduled(int stockAttempts, StockState stockState) {
    }
}
