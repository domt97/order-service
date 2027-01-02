package com.dotran.oms.order;

import com.dotran.oms.order.support.PostgresIT;
import com.zaxxer.hikari.HikariDataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import javax.sql.DataSource;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** V13 on a database that V12 code wrote: a scratch schema, as in {@link FlywayV5MigrationIT}. */
class FlywayV13MigrationIT extends PostgresIT {

    private static final String SCHEMA = "v13_it";
    private static final Instant CANCELLED = Instant.parse("2026-12-20T09:00:00Z");
    private static final Instant DECIDED = Instant.parse("2026-12-20T08:00:00Z");
    private static final Instant UPDATED = Instant.parse("2026-12-20T09:05:00Z");

    @Autowired
    private DataSource dataSource;

    private void migrateTo(String version) {
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").schemas(SCHEMA)
                .defaultSchema(SCHEMA).target(version).load().migrate();
    }

    @BeforeEach
    @AfterEach
    void dropSchema() {
        jdbc.execute("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE");
        ((HikariDataSource) dataSource).getHikariPoolMXBean().softEvictConnections();
    }

    private UUID row(String status, String stock) {
        UUID checkout = UUID.randomUUID();
        jdbc.update("INSERT INTO " + SCHEMA + ".checkouts (id, customer_id, cart_id, cart_version, status, content_hash, "
                + "causation_id, created_at, reserve_due_at) VALUES (?, ?, ?, 1, 'PENDING', repeat('a', 64), ?, now(), "
                + "now())", checkout, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO " + SCHEMA + ".orders (id, checkout_id, customer_id, merchant_id, store_id, store_code, "
                        + "local_date, order_seq, order_number, status, stock_state, currency, items_total, "
                        + "delivery_quote_id, recipient_name, phone, line1, city, country, placed_at, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, 'HCM01', DATE '2026-12-20', 1, ?, ?, ?, 'VND', 0, ?, 'r', 'p', 'l', 'c', 'VN', "
                        + "now(), now(), ?)", id, checkout, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                "N-" + id, status, stock, UUID.randomUUID(), Timestamp.from(UPDATED));
        return id;
    }

    /** Makes the order one the store saw, with the given times. */
    private UUID seen(UUID id, Instant decidedAt, Instant cancelledAt) {
        jdbc.update("UPDATE " + SCHEMA + ".orders SET confirmed_at = placed_at, reject_reason = CASE WHEN status = 'REJECTED' "
                        + "THEN 'TOO_BUSY' END, decided_at = CAST(? AS timestamptz), cancelled_at = CAST(? AS timestamptz), "
                        + "cancel_reason = CAST(? AS varchar) WHERE id = ?", at(decidedAt), at(cancelledAt),
                cancelledAt == null ? null : "CUSTOMER_CANCELLED", id);
        return id;
    }

    private static Timestamp at(Instant t) {
        return t == null ? null : Timestamp.from(t);
    }

    private Instant endedAt(UUID id) {
        OffsetDateTime at = jdbc.queryForObject("SELECT ended_at FROM " + SCHEMA + ".orders WHERE id = ?",
                OffsetDateTime.class, id);
        return at == null ? null : at.toInstant();
    }

    @Test
    @DisplayName("V13 gives every ended order the store saw its end (cancel, else decision, else last change) and leaves the others alone")
    void backfill() {
        migrateTo("12");
        UUID cancelled = seen(row("CANCELLED", "RELEASED"), null, CANCELLED);
        UUID cancelledByOldCode = seen(row("CANCELLED", "RELEASED"), null, null);
        UUID rejected = seen(row("REJECTED", "RELEASED"), DECIDED, null);
        UUID rejectedUnseen = row("REJECTED", "RESERVE_REJECTED");
        UUID waiting = row("PENDING", "RESERVE_SENT");

        migrateTo("13");

        assertThat(endedAt(cancelled)).isEqualTo(CANCELLED);
        assertThat(endedAt(cancelledByOldCode)).isEqualTo(UPDATED);
        assertThat(endedAt(rejected)).isEqualTo(DECIDED);
        assertThat(endedAt(rejectedUnseen)).isNull();
        assertThat(endedAt(waiting)).isNull();
        assertThat(count("SELECT count(*) FROM " + SCHEMA + ".flyway_schema_history WHERE version = '13' AND success"))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("after V13 an instance on V12 code still ends an order the store saw, without the new time")
    void olderInstance() {
        migrateTo("13");
        UUID id = seen(row("DELIVERING", "CONFIRMED"), DECIDED, null); // a status without a CHECK of its own; the store saw it
        assertThat(jdbc.update("UPDATE " + SCHEMA + ".orders SET status = 'CANCELLED', stock_state = 'RELEASED', "
                + "cancelled_at = now(), cancel_reason = 'CUSTOMER_CANCELLED' WHERE id = ?", id)).isEqualTo(1);
        assertThat(endedAt(id)).isNull();
    }
}
