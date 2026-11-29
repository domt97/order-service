package com.dotran.oms.order.infrastructure.rest.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.util.List;

public record StoreOrderPageResponse(
        List<StoreOrderResponse> items,
        @Schema(description = "Opaque; pass as `after` for the next page of the same status. Null on the last page")
        String nextCursor,
        @Schema(description = "The server's clock, to count down acceptDueAt") Instant serverTime) {
}
