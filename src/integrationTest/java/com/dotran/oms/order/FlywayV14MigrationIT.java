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
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** V14 on a database that V13 and V12 code wrote: a scratch schema, as in {@link FlywayV5MigrationIT}. */
class FlywayV14MigrationIT extends PostgresIT {

    private static final String SCHEMA = "v14_it";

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

    private UUID order(String status, String stock, boolean seen) {
        UUID checkout = UUID.randomUUID();
        jdbc.update("INSERT INTO " + SCHEMA + ".checkouts (id, customer_id, cart_id, cart_version, status, content_hash, "
                + "causation_id, created_at, reserve_due_at) VALUES (?, ?, ?, 1, 'PENDING', repeat('a', 64), ?, now(), "
                + "now())", checkout, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO " + SCHEMA + ".orders (id, checkout_id, customer_id, merchant_id, store_id, store_code, "
                        + "local_date, order_seq, order_number, status, stock_state, currency, items_total, "
                        + "delivery_quote_id, recipient_name, phone, line1, city, country, placed_at, created_at, updated_at, "
                        + "confirmed_at, cancelled_at, cancel_reason) "
                        + "VALUES (?, ?, ?, ?, ?, 'HCM01', DATE '2027-01-02', 1, ?, ?, ?, 'VND', 0, ?, 'r', 'p', 'l', 'c', 'VN', "
                        + "now(), now(), now(), CASE WHEN ? THEN now() END, CASE WHEN ? = 'CANCELLED' THEN "
                        + "TIMESTAMPTZ '2027-01-02 03:00:00Z' END, CASE WHEN ? = 'CANCELLED' THEN 'CUSTOMER_CANCELLED' END)",
                id, checkout, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "N-" + id, status, stock,
                UUID.randomUUID(), seen, status, status);
        return id;
    }

    private void delivery(UUID order, UUID merchant, String columns, String values) {
        jdbc.update("INSERT INTO " + SCHEMA + ".deliveries (order_id, merchant_id, cash_amount, currency, created_at, "
                + "updated_at, " + columns + ") VALUES (?, ?, 57000, 'VND', now(), now(), " + values + ")", order,
                merchant);
    }

    @Test
    @DisplayName("V14 fills the end an older instance left out since V13, and only for orders the store saw")
    void backfill() {
        migrateTo("13");
        UUID seen = order("CANCELLED", "RELEASED", true);
        UUID unseen = order("CANCELLED", "RELEASED", false);
        migrateTo("14");
        assertThat(count("SELECT count(*) FROM " + SCHEMA + ".orders WHERE id = ? AND ended_at = cancelled_at", seen))
                .isEqualTo(1);
        assertThat(count("SELECT count(*) FROM " + SCHEMA + ".orders WHERE id = ? AND ended_at IS NULL", unseen))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("the CHECKs: a due state has a time and no other does, a problem has its time, one delivery per existing order, of its merchant")
    void checks() {
        migrateTo("14");
        UUID id = order("DELIVERING", "CONFIRMED", true);
        UUID merchant = jdbc.queryForObject("SELECT merchant_id FROM " + SCHEMA + ".orders WHERE id = ?", UUID.class, id);
        for (String[] bad : new String[][]{{"state", "'BOOK_DUE'"}, {"state, next_at", "'BOOKED', now()"},
                {"state", "'LOST'"}, {"state, problem", "'BOOKED', 'REPORT_AFTER_CANCEL'"},
                {"state, problem_at", "'BOOKED', now()"}, {"state, problem, problem_at", "'BOOKED', 'OTHER', now()"},
                {"state, cash_collected", "'BOOKED', -1"}, {"state, attempts", "'BOOKED', -1"}}) {
            assertThatThrownBy(() -> delivery(id, merchant, bad[0], bad[1])).as(String.join(" ", bad))
                    .isInstanceOf(DataIntegrityViolationException.class);
        }
        assertThatThrownBy(() -> delivery(id, UUID.randomUUID(), "state", "'BOOKED'")).as("another merchant's")
                .isInstanceOf(DataIntegrityViolationException.class);
        delivery(id, merchant, "state, next_at", "'BOOK_DUE', now()");
        assertThatThrownBy(() -> delivery(id, merchant, "state", "'BOOKED'")).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> delivery(UUID.randomUUID(), merchant, "state", "'BOOKED'"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}
