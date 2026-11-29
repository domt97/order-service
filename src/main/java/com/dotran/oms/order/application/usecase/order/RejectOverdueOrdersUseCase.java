package com.dotran.oms.order.application.usecase.order;

/**
 * One run of the deadline job (BR-ORD-08, BR-ORD-16): rejects the orders whose store did not answer within the window
 * (ACCEPT_TIMEOUT) and releases their stock.
 */
public interface RejectOverdueOrdersUseCase {

    RunResult run();

    enum RunResult {
        /** Switched off ({@code app.acceptance.job.enabled=false}): the gauge was refreshed, nothing rejected. */
        DISABLED,
        /** Ended without stopping early (row failures included). */
        CLEAN,
        /** Stopped early: database down or a failure that names no order. */
        ABORTED
    }
}
