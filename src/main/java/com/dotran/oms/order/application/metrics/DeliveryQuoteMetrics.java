package com.dotran.oms.order.application.metrics;

import com.dotran.oms.order.domain.enums.DeliveryQuoteOutcome;

/** Outbound port for the delivery quotes' metrics. Tags never carry an id. */
public interface DeliveryQuoteMetrics {

    /** One store of an answered request. */
    void answered(DeliveryQuoteOutcome outcome);

    /** A request refused because too many were in progress. */
    void busy();

    void purged(int rows);

    /** A purge run that a failure ended: without the purge the table only grows. */
    void purgeFailed();
}
