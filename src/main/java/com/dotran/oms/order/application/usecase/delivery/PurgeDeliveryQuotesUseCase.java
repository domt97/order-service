package com.dotran.oms.order.application.usecase.delivery;

/** Deletes delivery quotes that no checkout can use any more. */
public interface PurgeDeliveryQuotesUseCase {

    /** One run, bounded by the run budget; returns how many rows it deleted. */
    int run();
}
