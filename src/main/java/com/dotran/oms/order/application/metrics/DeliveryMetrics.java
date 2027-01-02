package com.dotran.oms.order.application.metrics;

import com.dotran.oms.order.application.repository.DeliveryRepository.Oldest;
import com.dotran.oms.order.domain.enums.DeliveryProblem;

/** Outbound port for the delivery's metrics. Alerts are listed in the service CLAUDE.md. */
public interface DeliveryMetrics {

    /** One answer of the partner to a booking. */
    void booking(BookingResult result);

    /** A booking failed for the third time or more. */
    void bookingStuck();

    /** An order was accepted without a stored delivery fee (from before V11): it is not booked. */
    void feeMissing();

    /** Deliveries the job added for orders accepted by an older instance. */
    void addedLate(int count);

    void problem(DeliveryProblem problem);

    /** A report on an order that was never booked. */
    void unknownReport();

    /** The driver collected another amount than the order says. */
    void cashDiffers();

    /** Set by the booking job at the start of each run. */
    void oldest(Oldest oldest);

    enum BookingResult {
        BOOKED, REFUSED, FAILED
    }
}
