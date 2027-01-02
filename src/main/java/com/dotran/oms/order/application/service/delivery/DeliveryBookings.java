package com.dotran.oms.order.application.service.delivery;

import com.dotran.oms.order.application.metrics.DeliveryMetrics;
import com.dotran.oms.order.application.repository.DeliveryRepository;
import com.dotran.oms.order.domain.model.Order;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

/** Orders a driver for an order in the transaction that accepts it, by staff or automatically (BR-FUL-03). */
@Component
@RequiredArgsConstructor
@Slf4j
public class DeliveryBookings {

    private final DeliveryRepository deliveries;
    private final DeliveryMetrics metrics;

    /**
     * The caller holds the order's lock and has just accepted it. An order without a stored fee (only from before V11) is
     * not booked, because nobody knows the cash to collect: it is accepted all the same, and somebody has to look at it.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void accepted(Order order, Instant now) {
        if (order.deliveryFeeAmount() == null) {
            log.error("Accepted order has no delivery fee and is not booked: orderId={} merchantId={}",
                    order.id().getValue(), order.merchantId().getValue());
            metrics.feeMissing();
            return;
        }
        deliveries.insertDue(order.id(), order.merchantId(), order.itemsTotal().add(order.deliveryFeeAmount()),
                order.currency(), now);
    }
}
