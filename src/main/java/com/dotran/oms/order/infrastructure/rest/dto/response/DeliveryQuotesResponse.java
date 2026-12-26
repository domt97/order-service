package com.dotran.oms.order.infrastructure.rest.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/** One entry per store, in the order asked. */
public record DeliveryQuotesResponse(List<Quote> quotes) {

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(description = "Either quoteId, fee and currency, or a code")
    public record Quote(UUID storeId, UUID quoteId, BigDecimal fee, String currency,
                        @Schema(description = "DELIVERY_UNAVAILABLE: no delivery from this store; STORE_UNAVAILABLE: try "
                                + "again") String code) {
    }
}
