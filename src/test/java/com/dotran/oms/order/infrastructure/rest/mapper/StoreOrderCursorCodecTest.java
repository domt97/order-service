package com.dotran.oms.order.infrastructure.rest.mapper;

import com.dotran.oms.order.application.dto.order.StoreOrderCursor;
import com.dotran.oms.order.application.dto.order.StoreOrderList;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class StoreOrderCursorCodecTest {

    private static String b64(String raw) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    @DisplayName("round trip keeps the list, the sort key to the microsecond and the id; null encodes to null")
    void roundTrip() {
        StoreOrderCursor c = new StoreOrderCursor(StoreOrderList.REJECTED, Instant.parse("2026-11-26T10:00:00.123456Z"),
                UUID.randomUUID());
        String encoded = StoreOrderCursorCodec.encode(c);
        assertThat(encoded).doesNotContain("=", "+", "/");
        assertThat(StoreOrderCursorCodec.decode(encoded)).contains(c);
        assertThat(StoreOrderCursorCodec.encode(null)).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "!!!", "bm90LWEtY3Vyc29y"})
    @DisplayName("anything it did not write is empty: not base64, wrong parts")
    void garbage(String value) {
        assertThat(StoreOrderCursorCodec.decode(value)).isEmpty();
    }

    @Test
    @DisplayName("well-formed base64 with a bad list, time or id, an extra part, or over 200 characters is empty")
    void badParts() {
        String id = UUID.randomUUID().toString();
        assertThat(StoreOrderCursorCodec.decode(b64("CANCELLED|2026-11-26T10:00:00Z|" + id))).isEmpty();
        assertThat(StoreOrderCursorCodec.decode(b64("PLACED|yesterday|" + id))).isEmpty();
        assertThat(StoreOrderCursorCodec.decode(b64("PLACED|2026-11-26T10:00:00Z|1-2-3-4-5"))).isEmpty();
        assertThat(StoreOrderCursorCodec.decode(b64("PLACED|2026-11-26T10:00:00Z|" + id + "|x"))).isEmpty();
        assertThat(StoreOrderCursorCodec.decode(b64("PLACED|+1000000000-12-31T23:59:59Z|" + id))).as("no time of the database").isEmpty();
        assertThat(StoreOrderCursorCodec.decode("A".repeat(201))).isEmpty();
    }
}
