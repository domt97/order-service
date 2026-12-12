package com.dotran.oms.order.infrastructure.message.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;

/**
 * External DTO (anti-corruption layer) of stores-service's {@code MerchantMemberChanged} (oms-workspace
 * contracts/events). Every field is a {@link JsonNode} so that {@code MerchantMemberMapping} checks the JSON type
 * itself: Jackson would otherwise turn {@code "true"} or {@code 1} into a boolean and a number into a string. Unknown
 * fields are ignored (additive changes stay compatible).
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record MerchantMemberChangedMessage(JsonNode eventId, JsonNode eventType, JsonNode occurredAt,
                                           JsonNode merchantId, JsonNode memberId, JsonNode userId, JsonNode role,
                                           JsonNode allStores, JsonNode storeIds, JsonNode status, JsonNode version) {
}
