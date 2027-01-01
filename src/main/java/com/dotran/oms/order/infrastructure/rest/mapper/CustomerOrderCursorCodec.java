package com.dotran.oms.order.infrastructure.rest.mapper;

import com.dotran.oms.order.application.dto.order.CustomerOrderCursor;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;

/**
 * The opaque {@code after} cursor of a customer's orders: base64url (no padding) of {@code placedAt|id}. It names no
 * customer: the query always filters by the token's. Clients must not build or read it; its format may change.
 */
public final class CustomerOrderCursorCodec {

    private static final int MAX_LENGTH = 200;

    private CustomerOrderCursorCodec() {
    }

    public static String encode(CustomerOrderCursor cursor) {
        if (cursor == null) {
            return null;
        }
        String raw = cursor.placedAt() + "|" + cursor.id();
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    /** Empty for anything this codec did not write. */
    public static Optional<CustomerOrderCursor> decode(String value) {
        if (value == null || value.isEmpty() || value.length() > MAX_LENGTH) {
            return Optional.empty();
        }
        try {
            String[] parts = new String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8).split("\\|", -1);
            if (parts.length != 2) {
                return Optional.empty();
            }
            Instant placedAt = CursorTime.parse(parts[0]);
            UUID id = UUID.fromString(parts[1]);
            if (!id.toString().equals(parts[1])) {
                return Optional.empty();
            }
            return Optional.of(new CustomerOrderCursor(placedAt, id));
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }
}
