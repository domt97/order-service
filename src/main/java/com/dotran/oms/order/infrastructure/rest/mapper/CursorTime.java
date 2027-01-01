package com.dotran.oms.order.infrastructure.rest.mapper;

import java.time.Instant;

/** The time inside a cursor: one that Postgres cannot store would fail the query (500) instead of answering 400. */
final class CursorTime {

    private static final Instant EARLIEST = Instant.parse("2000-01-01T00:00:00Z");
    private static final Instant LATEST = Instant.parse("9999-12-31T00:00:00Z");

    private CursorTime() {
    }

    /** @throws java.time.DateTimeException for no instant, or one outside 2000 to 9999 */
    static Instant parse(String text) {
        Instant time = Instant.parse(text);
        if (time.isBefore(EARLIEST) || time.isAfter(LATEST)) {
            throw new java.time.DateTimeException("Outside 2000 to 9999");
        }
        return time;
    }
}
