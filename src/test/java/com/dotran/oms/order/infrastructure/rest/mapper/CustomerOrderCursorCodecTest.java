package com.dotran.oms.order.infrastructure.rest.mapper;

import com.dotran.oms.order.application.dto.order.CustomerOrderCursor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class CustomerOrderCursorCodecTest {

    private static final String ID = "3f0c8b1e-6f3b-4c56-9d1a-0c8c2f6f1a11";

    private static String b64(String raw) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    @DisplayName("round trip keeps the time to the microsecond and the id; null encodes to null")
    void roundTrip() {
        CustomerOrderCursor c = new CustomerOrderCursor(Instant.parse("2026-11-26T10:00:00.123456Z"), UUID.fromString(ID));
        String encoded = CustomerOrderCursorCodec.encode(c);
        assertThat(encoded).doesNotContain("=", "+", "/");
        assertThat(CustomerOrderCursorCodec.decode(encoded)).contains(c);
        assertThat(CustomerOrderCursorCodec.encode(null)).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"yesterday|" + ID, "2026-11-26T10:00:00Z|1-2-3-4-5", "2026-11-26T10:00:00Z|" + ID + "|x",
            "PLACED|2026-11-26T10:00:00Z|" + ID, "2026-11-26T10:00:00Z", "+1000000000-12-31T23:59:59Z|" + ID,
            "-1000000000-01-01T00:00:00Z|" + ID})
    @DisplayName("a bad time or id, a wrong number of parts, a store's cursor, or a time the database cannot hold is empty")
    void badParts(String raw) {
        assertThat(CustomerOrderCursorCodec.decode(b64(raw))).isEmpty();
    }

    @Test
    @DisplayName("nothing, not base64, or over 200 characters is empty")
    void garbage() {
        assertThat(CustomerOrderCursorCodec.decode(null)).isEmpty();
        assertThat(CustomerOrderCursorCodec.decode("")).isEmpty();
        assertThat(CustomerOrderCursorCodec.decode("!!!")).isEmpty();
        assertThat(CustomerOrderCursorCodec.decode("A".repeat(201))).isEmpty();
    }
}
