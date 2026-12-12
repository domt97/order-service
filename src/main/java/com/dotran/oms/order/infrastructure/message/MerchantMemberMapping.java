package com.dotran.oms.order.infrastructure.message;

import com.dotran.oms.core.domain.id.EventId;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.logging.LogSanitizer;
import com.dotran.oms.order.application.command.access.MemberSnapshotCmd;
import com.dotran.oms.order.application.service.access.InvalidMemberSnapshotException;
import com.dotran.oms.order.domain.enums.MemberRole;
import com.dotran.oms.order.infrastructure.message.dto.MerchantMemberChangedMessage;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.experimental.UtilityClass;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

/**
 * Maps a {@code MerchantMemberChanged} record to its command. Checks the JSON types itself (no coercion: {@code "true"}
 * is not a boolean, a number is not a user id), the ids ({@code UUID.fromString} alone accepts {@code 1-2-3-4-5}) and
 * that the record key is the member id (the topic is compacted by key). The cross-field rules are in
 * {@link MemberSnapshotCmd}; for a REMOVED snapshot {@code allStores} and {@code storeIds} are not read at all. Every
 * failure is an {@link InvalidMemberSnapshotException} naming the field only, never its value.
 */
@UtilityClass
class MerchantMemberMapping {

    static final String TOPIC = "MerchantMemberChanged";
    private static final String ACTIVE = "ACTIVE";
    private static final String REMOVED = "REMOVED";

    MemberSnapshotCmd toCmd(String key, MerchantMemberChangedMessage m) {
        if (!TOPIC.equals(text(m.eventType(), "eventType"))) {
            throw invalid("eventType is not " + TOPIC);
        }
        UUID memberId = uuid(m.memberId(), "memberId");
        if (key == null || !LogSanitizer.isUuid(key) || !UUID.fromString(key).equals(memberId)) {
            throw invalid("record key is not the memberId");
        }
        String status = text(m.status(), "status");
        if (!ACTIVE.equals(status) && !REMOVED.equals(status)) {
            throw invalid("status unknown");
        }
        boolean active = ACTIVE.equals(status);
        return new MemberSnapshotCmd(
                EventId.of(uuid(m.eventId(), "eventId")),
                MerchantId.of(uuid(m.merchantId(), "merchantId")),
                memberId,
                userId(m.userId()),
                role(m.role()),
                active,
                active && bool(m.allStores(), "allStores"),
                active ? storeIds(m.storeIds()) : List.of(),
                version(m.version()));
    }

    private static boolean missing(JsonNode node) {
        return node == null || node.isNull() || node.isMissingNode();
    }

    private static String text(JsonNode node, String field) {
        if (missing(node)) {
            throw invalid(field + " missing");
        }
        if (!node.isTextual()) {
            throw invalid(field + " not a string");
        }
        return node.textValue();
    }

    private static UUID uuid(JsonNode node, String field) {
        String value = text(node, field);
        if (!LogSanitizer.isUuid(value)) {
            throw invalid(field + " not a uuid");
        }
        return UUID.fromString(value);
    }

    /** The IdP subject: 1–255 characters, no control character, and no unpaired surrogate. */
    private static UserId userId(JsonNode node) {
        String value = text(node, "userId");
        boolean surrogate = value.codePoints()
                .anyMatch(c -> c >= Character.MIN_SURROGATE && c <= Character.MAX_SURROGATE);
        if (surrogate || !UserId.isValid(value)) {
            throw invalid("userId not a valid user id");
        }
        return UserId.of(value);
    }

    private static MemberRole role(JsonNode node) {
        String value = text(node, "role");
        return Arrays.stream(MemberRole.values()).filter(r -> r.name().equals(value)).findFirst()
                .orElseThrow(() -> invalid("role unknown"));
    }

    private static boolean bool(JsonNode node, String field) {
        if (missing(node)) {
            throw invalid(field + " missing");
        }
        if (!node.isBoolean()) {
            throw invalid(field + " not a boolean");
        }
        return node.booleanValue();
    }

    private static List<StoreId> storeIds(JsonNode node) {
        if (missing(node)) {
            throw invalid("storeIds missing");
        }
        if (!node.isArray()) {
            throw invalid("storeIds not an array");
        }
        if (node.size() > MemberSnapshotCmd.MAX_STORES) {
            throw invalid("storeIds: more than " + MemberSnapshotCmd.MAX_STORES);
        }
        List<StoreId> ids = new ArrayList<>(node.size());
        for (JsonNode entry : node) {
            if (missing(entry)) {
                throw invalid("storeIds: null entry");
            }
            ids.add(StoreId.of(uuid(entry, "storeIds")));
        }
        return ids;
    }

    /** A whole JSON number (1.0 counts, as in JSON Schema 2020-12); never {@code asLong()}, which overflows silently. */
    private static long version(JsonNode node) {
        if (missing(node)) {
            throw invalid("version missing");
        }
        if (!node.isNumber()) {
            throw invalid("version not a number");
        }
        try {
            return node.decimalValue().toBigIntegerExact().longValueExact();
        } catch (ArithmeticException | NumberFormatException e) {
            throw invalid("version not a whole number in range");
        }
    }

    private static InvalidMemberSnapshotException invalid(String rule) {
        return new InvalidMemberSnapshotException(rule);
    }
}
