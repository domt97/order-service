package com.dotran.oms.order.application.repository;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.OrderId;
import com.dotran.oms.order.application.client.DeliveryPartnerClient.Booking;
import com.dotran.oms.order.domain.enums.DeliveryProblem;
import com.dotran.oms.order.domain.enums.DeliveryState;
import com.dotran.oms.order.domain.model.Delivery;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/**
 * Deliveries, one per accepted order. Merchant-owned through the order: reads and writes by id filter by merchant (system
 * rule 4); the booking job's reads are system-wide by design. Everything runs in the caller's transaction. Lock order
 * (ADR 0007): an order before its delivery.
 */
public interface DeliveryRepository {

    /** A delivery to be booked now ({@code BOOK_DUE}); the caller holds the order's lock. False when it has one already. */
    boolean insertDue(OrderId orderId, MerchantId merchantId, BigDecimal cashAmount, String currency, Instant now);

    /**
     * Job: a delivery to be booked now for up to {@code limit} orders that are accepted, wait for their driver, have a
     * stored fee and no delivery (accepted by an instance that knew none). Orders locked by somebody else are skipped.
     * Returns how many were inserted.
     */
    int insertMissing(int limit, Instant now);

    /**
     * Job: takes the delivery that has waited longest for its booking, SKIP LOCKED, counts the attempt and keeps the row from
     * every other instance for {@code lease}. Empty when none is due.
     */
    Optional<Claim> claimBooking(Instant now, Duration lease);

    /** The partner has the booking. False, and nothing but a missing {@code partnerRef} written, when the claim is over. */
    boolean booked(Claim claim, String partnerRef, Instant now);

    /** The partner refused for good. False, nothing written, when the claim is over. */
    boolean refused(Claim claim, Instant now);

    /** To be tried again at {@code nextAt}. False, nothing written, when the claim is over. */
    boolean retry(Claim claim, Instant nextAt, Instant now);

    /** The merchant of a delivery, read without a lock: it never changes. Empty for an order that was never booked. */
    Optional<MerchantId> merchantOf(OrderId orderId);

    /** Locked FOR UPDATE; the caller locked the order before. */
    Optional<Delivery> lock(OrderId orderId, MerchantId merchantId);

    /**
     * What a report changes on the delivery. {@code provesBooking}: BOOKED, whatever the job had to do. {@code cashCollected}
     * and {@code problem} (null: none) are kept only the first time.
     */
    void reported(OrderId orderId, MerchantId merchantId, boolean provesBooking, BigDecimal cashCollected,
                  DeliveryProblem problem, Instant now);

    /** For the gauges, system-wide. */
    Oldest oldest();

    /** One booking call: the answer counts only while the row is still in {@code state} with these {@code attempts}. */
    record Claim(OrderId orderId, MerchantId merchantId, DeliveryState state, int attempts, Booking booking) {
    }

    /** Each null when there is none. */
    record Oldest(Instant bookingDue, Instant readyForPickUp, Instant onItsWay) {
    }
}
