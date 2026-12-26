package com.dotran.oms.order.infrastructure.rest.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;
import java.util.UUID;

/**
 * An address and the stores to deliver from. No constraint annotations: the use case checks it (BR-ORD-15). A name or a
 * phone that is sent anyway is ignored. Prints without the address.
 */
@Schema(description = "Where to deliver, and from which stores")
public record DeliveryQuotesRequest(Address address, List<Store> stores) {

    @Schema(description = "line1 (max 255), city (max 100) and country (two capital letters) are required; line2 max 255, "
            + "ward and district max 100, postalCode max 20")
    public record Address(String line1, String line2, String ward, String district, String city, String country,
                          String postalCode) {

        @Override
        public String toString() {
            return "Address[redacted]";
        }
    }

    public record Store(UUID merchantId, UUID storeId) {
    }
}
