package com.dotran.oms.order.infrastructure.rest.mapper;

import com.dotran.oms.order.application.dto.order.StoreOrderCursor;
import com.dotran.oms.order.application.dto.order.StoreOrderList;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;

/**
 * The opaque {@code after} cursor: base64url (no padding) of {@code list|sortKey|id}. Clients must not build or read it;
 * its format may change.
 */
public final class StoreOrderCursorCodec {

    private static final int MAX_LENGTH = 200;

    private StoreOrderCursorCodec() {
    }

    public static String encode(StoreOrderCursor cursor) {
        if (cursor == null) {
            return null;
        }
        String raw = cursor.list().name() + "|" + cursor.sortKey() + "|" + cursor.id();
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    /** Empty for anything this codec did not write. */
    public static Optional<StoreOrderCursor> decode(String value) {
        if (value == null || value.isEmpty() || value.length() > MAX_LENGTH) {
            return Optional.empty();
        }
        try {
            String[] parts = new String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8).split("\\|", -1);
            if (parts.length != 3) {
                return Optional.empty();
            }
            UUID id = UUID.fromString(parts[2]);
            if (!id.toString().equals(parts[2])) {
                return Optional.empty();
            }
            return Optional.of(new StoreOrderCursor(StoreOrderList.valueOf(parts[0]), Instant.parse(parts[1]), id));
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }
}
