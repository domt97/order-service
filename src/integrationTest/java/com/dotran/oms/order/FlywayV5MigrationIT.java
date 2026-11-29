package com.dotran.oms.order;

import com.dotran.oms.order.support.PostgresIT;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import com.zaxxer.hikari.HikariDataSource;

import javax.sql.DataSource;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * V5 on a database that V4 code (or pre-V4 code during the rollout) wrote: a scratch schema migrated to V4, seeded, then
 * migrated to V5. Flyway runs on the application DataSource (logServerErrorDetail=false) and sets the search_path of the
 * connections it uses; the test uses qualified names only and evicts the pool's connections before and after each test,
 * so the other ITs always get a connection on schema {@code orders}.
 */
class FlywayV5MigrationIT extends PostgresIT {

    private static final String SCHEMA = "v5_it";
    private static final List<String> V5_CHECKS = List.of("ck_orders_awaiting_due", "ck_orders_accepted_at",
            "ck_orders_accept_decided", "ck_orders_rejected_decided", "ck_orders_rejected_reason", "ck_orders_promised");
    private static final Timestamp CONFIRMED = Timestamp.from(Instant.parse("2026-11-26T09:00:00Z"));
    private static final Instant UPDATED = Instant.parse("2026-11-26T10:00:00Z");

    @Autowired
    private DataSource dataSource;

    private Flyway flyway(String target) {
        var config = Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").schemas(SCHEMA)
                .defaultSchema(SCHEMA);
        return config.target(target).load();
    }

    @BeforeEach
    @AfterEach
    void dropSchema() {
        jdbc.execute("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE");
        // Whatever Flyway left on the connections it used: the next borrow gets a fresh one (search_path = orders).
        ((HikariDataSource) dataSource).getHikariPoolMXBean().softEvictConnections();
    }

    /** An order row as V3 or V4 code writes it, in the scratch schema. */
    private UUID row(String status, String stock, Timestamp confirmedAt, Timestamp dueAt, Timestamp decidedAt,
                     String reason) {
        UUID checkout = UUID.randomUUID();
        jdbc.update("INSERT INTO " + SCHEMA + ".checkouts (id, customer_id, cart_id, cart_version, status, content_hash, "
                + "causation_id, created_at, reserve_due_at) VALUES (?, ?, ?, 1, 'PENDING', repeat('a', 64), ?, now(), "
                + "now())", checkout, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        UUID id = UUID.randomUUID();
        boolean numbered = !status.equals("PENDING");
        jdbc.update("INSERT INTO " + SCHEMA + ".orders (id, checkout_id, customer_id, merchant_id, store_id, store_code, "
                        + "local_date, order_seq, order_number, status, stock_state, stock_due_at, currency, items_total, "
                        + "delivery_quote_id, recipient_name, phone, line1, city, country, confirmed_at, accept_due_at, "
                        + "decided_at, reject_reason, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, 'HCM01', DATE '2026-11-26', CAST(? AS int), CAST(? AS varchar), ?, ?, "
                        + "CASE WHEN ? IN ('CONFIRM_SENT', 'RELEASE_SENT') THEN now() END, 'VND', 0, ?, 'r', 'p', 'l', "
                        + "'c', 'VN', CAST(? AS timestamptz), CAST(? AS timestamptz), CAST(? AS timestamptz), "
                        + "CAST(? AS varchar), now(), ?)",
                id, checkout, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), numbered ? 1 : null,
                numbered ? "N-" + id : null, status, stock, stock, UUID.randomUUID(), confirmedAt, dueAt, decidedAt,
                reason, Timestamp.from(UPDATED));
        return id;
    }

    private Instant due(UUID id) {
        OffsetDateTime t = jdbc.queryForObject("SELECT accept_due_at FROM " + SCHEMA + ".orders WHERE id = ?",
                OffsetDateTime.class, id);
        return t == null ? null : t.toInstant();
    }

    private List<String> v5Constraints(boolean validated) {
        return jdbc.queryForList("SELECT conname FROM pg_constraint WHERE conrelid = CAST(? AS regclass) "
                + "AND conname = ANY (?) AND convalidated = ? ORDER BY conname", String.class, SCHEMA + ".orders",
                V5_CHECKS.toArray(String[]::new), validated);
    }

    @Test
    @DisplayName("V5 backfills waiting orders without a deadline (confirmed_at, else updated_at, + 5 min), leaves the rest, validates every CHECK")
    void backfillAndChecks() {
        flyway("4").migrate();
        Timestamp kept = Timestamp.from(Instant.parse("2026-11-26T09:03:00Z"));
        UUID oldWaiting = row("PLACED", "CONFIRMED", CONFIRMED, null, null, null);
        UUID unconfirmed = row("PLACED", "CONFIRMED", null, null, null, null);
        UUID newWaiting = row("PLACED", "CONFIRMED", CONFIRMED, kept, null, null);
        UUID finalizing = row("PLACED", "CONFIRM_SENT", null, null, null, null);
        UUID sagaRejected = row("REJECTED", "RESERVE_REJECTED", null, null, null, null);
        UUID cancelled = row("CANCELLED", "RELEASE_SENT", null, null, null, null);
        UUID pending = row("PENDING", "RESERVE_SENT", null, null, null, null);
        UUID storeRejected = row("REJECTED", "RELEASE_SENT", CONFIRMED, kept, kept, "TOO_BUSY");
        // auto-accepted by V4 code: no deadline, accepted and decided at the confirmation, a promised ready time
        UUID autoAccepted = row("ACCEPTED", "CONFIRMED", CONFIRMED, null, CONFIRMED, null);
        jdbc.update("UPDATE " + SCHEMA + ".orders SET accepted_at = decided_at, promised_ready_at = decided_at "
                + "+ INTERVAL '15 minutes' WHERE id = ?", autoAccepted);

        flyway("5").migrate();

        assertThat(count("SELECT count(*) FROM " + SCHEMA + ".flyway_schema_history WHERE version = '5' AND success"))
                .isEqualTo(1);
        assertThat(due(oldWaiting)).isEqualTo(Instant.parse("2026-11-26T09:05:00Z"));
        assertThat(due(unconfirmed)).isEqualTo(UPDATED.plusSeconds(300));
        assertThat(due(newWaiting)).isEqualTo(kept.toInstant());
        assertThat(due(storeRejected)).isEqualTo(kept.toInstant());
        for (UUID untouched : List.of(finalizing, sagaRejected, cancelled, pending, autoAccepted)) {
            assertThat(due(untouched)).isNull();
        }
        assertThat(v5Constraints(true)).containsExactlyInAnyOrderElementsOf(V5_CHECKS);
        assertThat(v5Constraints(false)).isEmpty();
        assertThat(jdbc.queryForObject("SELECT current_schema()", String.class)).isEqualTo("orders");
    }

    @Test
    @DisplayName("V5 on a row no code writes (ACCEPTED without accepted_at): migrate fails, nothing of V5 stays")
    void brokenRowRollsBack() {
        flyway("4").migrate();
        UUID waiting = row("PLACED", "CONFIRMED", CONFIRMED, null, null, null);
        row("ACCEPTED", "CONFIRMED", CONFIRMED, null, CONFIRMED, null);

        assertThatThrownBy(() -> flyway("5").migrate()).isInstanceOf(FlywayException.class)
                .hasMessageContaining("ck_orders_accepted_at");

        assertThat(count("SELECT count(*) FROM " + SCHEMA + ".flyway_schema_history WHERE version = '5'")).isZero();
        assertThat(v5Constraints(true)).isEmpty();
        assertThat(v5Constraints(false)).isEmpty();
        assertThat(due(waiting)).isNull(); // the backfill rolled back with the rest
        // the application's schema is untouched by the scratch migrations
        assertThat(jdbc.queryForObject("SELECT current_schema()", String.class)).isEqualTo("orders");
    }
}
