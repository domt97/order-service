package com.dotran.oms.order;

import com.dotran.oms.order.support.PostgresIT;
import com.zaxxer.hikari.HikariDataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;

import javax.sql.DataSource;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** V12 on a database that V11 code wrote: a scratch schema, as in {@link FlywayV5MigrationIT}. */
class FlywayV12MigrationIT extends PostgresIT {

    private static final String SCHEMA = "v12_it";
    private static final Instant CANCELLED = Instant.parse("2026-12-20T09:00:00Z");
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

    private String cancelled(UUID id) {
        return jdbc.queryForObject("SELECT cancelled_at, cancel_reason FROM " + SCHEMA + ".orders WHERE id = ?",
                (rs, i) -> {
                    OffsetDateTime at = rs.getObject(1, OffsetDateTime.class);
                    return (at == null ? null : at.toInstant()) + "/" + rs.getString(2);
                }, id);
    }

    @Test
    @DisplayName("V12 gives cancelled orders their time (history, else the last change) and reason, and leaves the others alone")
    void backfill() {
        migrateTo("11");
        UUID withHistory = row("CANCELLED", "RELEASED");
        jdbc.update("INSERT INTO " + SCHEMA + ".order_transitions (order_id, from_status, to_status, actor, reason, at) "
                + "VALUES (?, 'PLACED', 'CANCELLED', 'SYSTEM', 'STOCK_NOT_CONFIRMED', ?)", withHistory,
                Timestamp.from(CANCELLED));
        UUID withoutHistory = row("CANCELLED", "RELEASED");
        UUID rejected = row("REJECTED", "RESERVE_REJECTED");

        migrateTo("12");

        assertThat(cancelled(withHistory)).isEqualTo(CANCELLED + "/STOCK_NOT_CONFIRMED");
        assertThat(cancelled(withoutHistory)).isEqualTo(UPDATED + "/STOCK_NOT_CONFIRMED");
        assertThat(cancelled(rejected)).isEqualTo("null/null");
        assertThat(count("SELECT count(*) FROM " + SCHEMA + ".flyway_schema_history WHERE version = '12' AND success"))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("V12 CHECKs: known reasons, both or none, only when cancelled; cancelling without both (V11 code) still works")
    void checks() {
        migrateTo("12");
        UUID id = row("PENDING", "RESERVE_SENT");
        assertThat(jdbc.update("UPDATE " + SCHEMA + ".orders SET status = 'CANCELLED', stock_state = 'RELEASED' WHERE id = ?",
                id)).as("as an instance on V11 code cancels").isEqualTo(1);
        String set = "UPDATE " + SCHEMA + ".orders SET cancelled_at = CAST(? AS timestamptz), "
                + "cancel_reason = CAST(? AS varchar) WHERE id = ?";
        Timestamp at = Timestamp.from(CANCELLED);
        assertThatThrownBy(() -> jdbc.update(set, at, "OTHER", id)).isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_orders_cancel_reason");
        assertThatThrownBy(() -> jdbc.update(set, at, null, id)).isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_orders_cancelled");
        assertThatThrownBy(() -> jdbc.update(set, at, "CUSTOMER_CANCELLED", row("REJECTED", "RESERVE_REJECTED")))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("ck_orders_cancelled");
        assertThat(jdbc.update(set, at, "CUSTOMER_CANCELLED", id)).isEqualTo(1);
    }
}
