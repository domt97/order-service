package com.dotran.oms.order.application.usecase.delivery;

import com.dotran.oms.order.application.command.delivery.QuoteDeliveryCmd;
import com.dotran.oms.order.application.dto.delivery.StoreDeliveryQuote;

import java.util.List;

/** The delivery fee per store before the checkout (BR-PRC-03). */
public interface QuoteDeliveryUseCase {

    /** One answer per store, in the order asked. */
    List<StoreDeliveryQuote> quote(QuoteDeliveryCmd cmd);
}
