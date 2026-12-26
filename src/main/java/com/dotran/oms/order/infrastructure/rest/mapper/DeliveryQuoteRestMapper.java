package com.dotran.oms.order.infrastructure.rest.mapper;

import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.order.application.command.checkout.PlaceCheckoutCmd;
import com.dotran.oms.order.application.command.delivery.QuoteDeliveryCmd;
import com.dotran.oms.order.application.dto.delivery.StoreDeliveryQuote;
import com.dotran.oms.order.infrastructure.rest.dto.request.DeliveryQuotesRequest;
import com.dotran.oms.order.infrastructure.rest.dto.response.DeliveryQuotesResponse;
import lombok.experimental.UtilityClass;

import java.util.List;

/** Request to command (anything may be null: the use case checks it) and answers to response. */
@UtilityClass
public class DeliveryQuoteRestMapper {

    public static QuoteDeliveryCmd toCommand(CustomerId customerId, DeliveryQuotesRequest request) {
        DeliveryQuotesRequest.Address a = request.address();
        return new QuoteDeliveryCmd(customerId,
                a == null ? null : new PlaceCheckoutCmd.Address(a.line1(), a.line2(), a.ward(), a.district(), a.city(),
                        a.country(), a.postalCode()),
                request.stores() == null ? null : request.stores().stream()
                        .map(s -> s == null ? null : new QuoteDeliveryCmd.Store(s.merchantId(), s.storeId())).toList());
    }

    public static DeliveryQuotesResponse toResponse(List<StoreDeliveryQuote> quotes) {
        return new DeliveryQuotesResponse(quotes.stream().map(q -> q.fee() == null
                ? new DeliveryQuotesResponse.Quote(q.storeId(), null, null, null, q.outcome().name())
                : new DeliveryQuotesResponse.Quote(q.storeId(), q.quoteId(), q.fee().amount(), q.fee().currency(), null))
                .toList());
    }
}
