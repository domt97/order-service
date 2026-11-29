package com.dotran.oms.order.infrastructure.rest.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;

/** A String, not an enum: an unknown code is a 400 ErrorResponse from the service, never a JSON parse error. */
public record RejectOrderRequest(
        @Schema(description = "Why the store rejects the order", allowableValues = {"OUT_OF_STOCK", "TOO_BUSY",
                "STORE_CLOSING", "OTHER"}, requiredMode = Schema.RequiredMode.REQUIRED)
        @NotNull String reason) {
}
