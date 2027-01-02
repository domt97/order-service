package com.dotran.oms.order.application.usecase.delivery;

/** One run of the booking job: accepted orders are booked with the delivery partner (BR-FUL-03). */
public interface BookDeliveriesUseCase {

    RunResult run();

    enum RunResult {
        /** Switched off ({@code app.delivery.job.enabled=false}) or no partner: the gauges were refreshed, nothing booked. */
        DISABLED,
        /** Ended without stopping early (failed bookings included). */
        CLEAN,
        /** Stopped early: database down or a failure that names no order. */
        ABORTED
    }
}
