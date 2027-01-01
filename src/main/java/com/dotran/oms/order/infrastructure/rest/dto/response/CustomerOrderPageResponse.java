package com.dotran.oms.order.infrastructure.rest.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record CustomerOrderPageResponse(
        @Schema(description = "Whose orders these are: drop the answer when it is not the signed-in customer")
        UUID customerId,
        List<CustomerOrderResponse> orders,
        @Schema(description = "Opaque; pass as `after` for the next page. Null on the last page") String nextCursor,
        @Schema(description = "The server's clock, to count down acceptDueAt") Instant serverTime) {
}
