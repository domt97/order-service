package com.dotran.oms.order;

import org.springframework.beans.factory.annotation.Autowired;
import com.dotran.oms.order.support.Orders;
import com.dotran.oms.order.domain.model.Checkout;
import com.dotran.oms.order.application.repository.CheckoutRepository;
import com.dotran.oms.order.support.PostgresIT;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Flyway with the settings of application.yaml on an empty database: everything lands in schema {@code orders}. */
class FlywayMigrationIT extends PostgresIT {

    @Autowired
    private CheckoutRepository checkouts;

    @org.springframework.beans.factory.annotation.Autowired
    private org.flywaydb.core.Flyway flyway;

    @org.springframework.beans.factory.annotation.Autowired
    private javax.sql.DataSource dataSource;

    @Test
    @DisplayName("BR-ORD-15: Flyway migrates through the application DataSource (logServerErrorDetail=false)")
    void flywayUsesTheApplicationDataSource() {
        assertThat(flyway.getConfiguration().getDataSource()).isSameAs(dataSource);
    }

    @Test
    @DisplayName("V1 to V12 applied into schema orders, with its history table")
    void schemaAndHistoryInOrders() {
        assertThat(count("SELECT count(*) FROM information_schema.schemata WHERE schema_name = 'orders'")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM information_schema.tables "
                + "WHERE table_schema = 'orders' AND table_name IN ('flyway_schema_history', 'outbox_events', 'checkouts', "
                + "'orders', 'order_lines', 'store_day_counters', 'order_transitions', 'store_access', 'delivery_quotes')"))
                .isEqualTo(9);
        assertThat(count("SELECT count(*) FROM orders.flyway_schema_history "
                + "WHERE version IN ('1', '2', '3', '4', '5', '6', '7', '8', '9', '10', '11', '12') AND success"))
                .isEqualTo(12);
        assertThat(jdbc.queryForObject("SELECT current_schema()", String.class)).isEqualTo("orders");
    }

    @Test
    @DisplayName("nothing is created in schema public")
    void nothingInPublic() {
        assertThat(count("SELECT count(*) FROM information_schema.tables WHERE table_schema = 'public'")).isZero();
    }

    @Test
    @DisplayName("outbox scope CHECK: exactly one of customer_id and merchant_id")
    void outboxScope() {
        String insert = "INSERT INTO outbox_events (id, merchant_id, customer_id, aggregate_type, aggregate_id, "
                + "event_type, payload, created_at) VALUES (?, ?, ?, 'Checkout', ?, 'X', '{}', now())";
        assertThatThrownBy(() -> jdbc.update(insert, UUID.randomUUID(), null, null, UUID.randomUUID()))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID())).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(jdbc.update(insert, UUID.randomUUID(), null, UUID.randomUUID(), UUID.randomUUID())).isEqualTo(1);
    }

    @Test
    @DisplayName("checkouts: status CHECK, reasons required for REJECTED/STALE/EXPIRED, reserve_due_at for PENDING")
    void checkoutChecks() {
        String insert = "INSERT INTO checkouts (id, customer_id, cart_id, cart_version, status, content_hash, reasons, "
                + "causation_id, created_at, reserve_due_at) "
                + "VALUES (?, ?, ?, 1, ?, repeat('a', 64), CAST(? AS jsonb), ?, now(), now() + interval '150 seconds')";
        String noDue = "INSERT INTO checkouts (id, customer_id, cart_id, cart_version, status, content_hash, "
                + "causation_id, created_at) VALUES (?, ?, ?, 1, 'PENDING', repeat('a', 64), ?, now())";
        assertThatThrownBy(() -> jdbc.update(noDue, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID())).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "DONE",
                "[]", UUID.randomUUID())).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "REJECTED",
                null, UUID.randomUUID())).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(jdbc.update(insert, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "PENDING", null,
                UUID.randomUUID())).isEqualTo(1);
    }

    @Test
    @DisplayName("orders: due time required in CONFIRM_SENT/RELEASE_SENT, number required once PLACED, lines >= 0")
    void orderChecks() {
        UUID checkout = UUID.randomUUID();
        jdbc.update("INSERT INTO checkouts (id, customer_id, cart_id, cart_version, status, content_hash, "
                + "causation_id, created_at, reserve_due_at) VALUES (?, ?, ?, 1, 'PENDING', repeat('a', 64), ?, now(), "
                + "now())", checkout, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        String insert = "INSERT INTO orders (id, checkout_id, customer_id, merchant_id, store_id, store_code, "
                + "local_date, order_seq, order_number, status, stock_state, stock_due_at, currency, items_total, "
                + "delivery_quote_id, recipient_name, phone, line1, city, country, created_at, updated_at) "
                + "VALUES (?, ?, ?, ?, ?, 'HCM01', DATE '2026-11-21', ?, ?, ?, ?, ?, 'VND', 0, ?, 'r', 'p', 'l', 'c', "
                + "'VN', now(), now())";
        java.util.function.Function<Object[], Integer> order = a -> jdbc.update(insert, UUID.randomUUID(), checkout,
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), a[0], a[1], a[2], a[3], a[4],
                UUID.randomUUID());
        // RELEASE_SENT without a due time
        assertThatThrownBy(() -> order.apply(new Object[]{null, null, "REJECTED", "RELEASE_SENT", null}))
                .isInstanceOf(DataIntegrityViolationException.class);
        // PLACED without a number
        assertThatThrownBy(() -> order.apply(new Object[]{null, null, "PLACED", "CONFIRM_SENT",
                java.sql.Timestamp.from(java.time.Instant.now())})).isInstanceOf(DataIntegrityViolationException.class);
        // seq without number
        assertThatThrownBy(() -> order.apply(new Object[]{1, null, "PENDING", "RESERVE_SENT", null}))
                .isInstanceOf(DataIntegrityViolationException.class);
        UUID ok = UUID.randomUUID();
        assertThat(jdbc.update(insert, ok, checkout, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), null,
                null, "PENDING", "RESERVE_SENT", null, UUID.randomUUID())).isEqualTo(1);
        String line = "INSERT INTO order_lines (id, order_id, cart_line_id, product_id, sku, product_name, quantity, "
                + "unit_price, currency, line_total) VALUES (?, ?, ?, ?, ?, 'p', ?, ?, 'VND', ?)";
        assertThatThrownBy(() -> jdbc.update(line, UUID.randomUUID(), ok, UUID.randomUUID(), UUID.randomUUID(), "A",
                1, -1, 0)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(line, UUID.randomUUID(), ok, UUID.randomUUID(), UUID.randomUUID(), "B",
                100, 1, 100)).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(jdbc.update(line, UUID.randomUUID(), ok, UUID.randomUUID(), UUID.randomUUID(), "C", 1, 0, 0))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("V7: the history insert's column list still works; a user id only on a STORE row")
    void actorUserCheck() {
        UUID checkout = checkoutRow();
        UUID order = UUID.randomUUID();
        assertThat(orderRow(order, checkout, "PENDING", "RESERVE_SENT", null, null, null, null)).isEqualTo(1);
        // The exact column list of OrderPersistenceAdapter.INSERT_HISTORY (no actor_user_id): NULL.
        assertThat(jdbc.update("INSERT INTO order_transitions (order_id, from_status, to_status, actor, reason, at) "
                + "VALUES (?, NULL, 'PENDING', 'SYSTEM', 'PLACEMENT', now())", order)).isEqualTo(1);
        String withUser = "INSERT INTO order_transitions (order_id, from_status, to_status, actor, reason, at, "
                + "actor_user_id) VALUES (?, 'PLACED', 'ACCEPTED', ?, 'STORE_ACCEPT', now(), ?)";
        assertThatThrownBy(() -> jdbc.update(withUser, order, "SYSTEM", "kc-user-1"))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_order_transitions_actor_user");
        assertThat(jdbc.update(withUser, order, "STORE", "kc-user-1")).isEqualTo(1);
        assertThat(jdbc.update(withUser, order, "STORE", null)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM order_transitions WHERE order_id = ? AND actor_user_id IS NULL", order))
                .isEqualTo(2);
    }

    @Test
    @DisplayName("V8: a line without a note column in its insert gets NULL; 100 code points fit, 101 do not")
    void orderLineNote() {
        UUID order = UUID.randomUUID();
        assertThat(orderRow(order, checkoutRow(), "PENDING", "RESERVE_SENT", null, null, null, null)).isEqualTo(1);
        // The column list of the insert before V8 (an instance still running the old code).
        assertThat(jdbc.update("INSERT INTO order_lines (id, order_id, cart_line_id, product_id, sku, product_name, "
                + "sku_name, quantity, unit_price, currency, line_total) VALUES (?, ?, ?, ?, 'A', 'p', NULL, 1, 1, 'VND', 1)",
                UUID.randomUUID(), order, UUID.randomUUID(), UUID.randomUUID())).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM order_lines WHERE order_id = ? AND note IS NULL", order)).isEqualTo(1);
        String emoji = "\uD83D\uDE00";
        assertThat(jdbc.update("UPDATE order_lines SET note = ? WHERE order_id = ?", emoji.repeat(100), order))
                .isEqualTo(1);
        assertThatThrownBy(() -> jdbc.update("UPDATE order_lines SET note = ? WHERE order_id = ?", emoji.repeat(101),
                order)).isInstanceOf(DataIntegrityViolationException.class);
    }

    private UUID checkoutRow() {
        UUID checkout = UUID.randomUUID();
        jdbc.update("INSERT INTO checkouts (id, customer_id, cart_id, cart_version, status, content_hash, "
                + "causation_id, created_at, reserve_due_at) VALUES (?, ?, ?, 1, 'PENDING', repeat('a', 64), ?, now(), "
                + "now())", checkout, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        return checkout;
    }

    /** A numbered order row in the given state, with the given V4 columns; an ACCEPTED one has accepted_at = decided_at. */
    private int orderRow(UUID id, UUID checkout, String status, String stock, Object confirmedAt, Object decidedAt,
                         Object preparation, Object rejectReason) {
        return jdbc.update("INSERT INTO orders (id, checkout_id, customer_id, merchant_id, store_id, store_code, "
                        + "local_date, order_seq, order_number, status, stock_state, currency, items_total, "
                        + "delivery_quote_id, recipient_name, phone, line1, city, country, confirmed_at, decided_at, "
                        + "accepted_at, preparation_minutes, reject_reason, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, 'HCM01', DATE '2026-11-21', 1, ?, ?, ?, 'VND', 0, ?, 'r', 'p', 'l', "
                        + "'c', 'VN', CAST(? AS timestamptz), CAST(? AS timestamptz), CAST(? AS timestamptz), CAST(? AS int), "
                        + "CAST(? AS varchar), now(), "
                        + "TIMESTAMPTZ '2026-11-26 10:00:00+00')",
                id, checkout, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "N-" + id, status, stock,
                UUID.randomUUID(), confirmedAt, decidedAt, "ACCEPTED".equals(status) ? decidedAt : null, preparation,
                rejectReason);
    }

    @Test
    @DisplayName("V4: preparation > 0, reject reasons from the fixed list, decided only when confirmed; auto_accept false")
    void acceptanceChecks() {
        UUID checkout = checkoutRow();
        java.sql.Timestamp at = java.sql.Timestamp.from(java.time.Instant.parse("2026-11-26T10:00:00Z"));
        assertThatThrownBy(() -> orderRow(UUID.randomUUID(), checkout, "ACCEPTED", "CONFIRMED", at, at, 0, null))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("ck_orders_preparation");
        assertThatThrownBy(() -> orderRow(UUID.randomUUID(), checkout, "ACCEPTED", "CONFIRMED", at, at, null,
                "NOT_A_CODE")).isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_orders_reject_reason");
        // decided, but the store never saw it (no confirmation)
        assertThatThrownBy(() -> orderRow(UUID.randomUUID(), checkout, "REJECTED", "RELEASED", null, at, null,
                "OTHER")).isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_orders_decided_confirmed");
        UUID ok = UUID.randomUUID();
        assertThat(orderRow(ok, checkout, "REJECTED", "RELEASED", at, at, 15, "ACCEPT_TIMEOUT")).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT auto_accept FROM orders WHERE id = ?", Boolean.class, ok)).isFalse();
    }
    /** An order row with every acceptance column given (null = NULL); numbered, so any status passes V3's CHECKs. */
    private void acceptanceRow(UUID id, String status, String stock, Object confirmedAt, Object dueAt, Object acceptedAt,
                               Object decidedAt, Object reason, Object promisedAt) {
        jdbc.update("INSERT INTO orders (id, checkout_id, customer_id, merchant_id, store_id, store_code, local_date, "
                        + "order_seq, order_number, status, stock_state, stock_due_at, currency, items_total, "
                        + "delivery_quote_id, recipient_name, phone, line1, city, country, confirmed_at, accept_due_at, "
                        + "accepted_at, decided_at, reject_reason, promised_ready_at, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, 'HCM01', DATE '2026-11-26', 1, ?, ?, ?, "
                        + "CASE WHEN ? IN ('CONFIRM_SENT', 'RELEASE_SENT') THEN now() END, 'VND', 0, ?, 'r', 'p', 'l', "
                        + "'c', 'VN', CAST(? AS timestamptz), CAST(? AS timestamptz), CAST(? AS timestamptz), "
                        + "CAST(? AS timestamptz), CAST(? AS varchar), CAST(? AS timestamptz), now(), now())",
                id, checkoutRow(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "N-" + id, status, stock,
                stock, UUID.randomUUID(), confirmedAt, dueAt, acceptedAt, decidedAt, reason, promisedAt);
    }

    private void refused(String constraint, String status, String stock, Object confirmedAt, Object dueAt,
                         Object acceptedAt, Object decidedAt, Object reason, Object promisedAt) {
        assertThatThrownBy(() -> acceptanceRow(UUID.randomUUID(), status, stock, confirmedAt, dueAt, acceptedAt,
                decidedAt, reason, promisedAt))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining(constraint);
    }

    @Test
    @DisplayName("V5: each acceptance CHECK refuses its broken row (by name) and allows the legal neighbours")
    void v5AcceptanceChecks() {
        java.sql.Timestamp at = java.sql.Timestamp.from(java.time.Instant.parse("2026-11-26T10:00:00Z"));
        java.sql.Timestamp due = java.sql.Timestamp.from(java.time.Instant.parse("2026-11-26T10:05:00Z"));

        refused("ck_orders_awaiting_due", "PLACED", "CONFIRMED", at, null, null, null, null, null);
        refused("ck_orders_accepted_at", "ACCEPTED", "CONFIRMED", at, null, null, at, null, null);
        refused("ck_orders_accept_decided", "ACCEPTED", "CONFIRMED", at, null, at, null, null, null);
        refused("ck_orders_rejected_decided", "REJECTED", "RELEASE_SENT", at, due, null, null, null, null);
        refused("ck_orders_rejected_reason", "REJECTED", "RELEASE_SENT", at, due, null, at, null, null);
        refused("ck_orders_promised", "PLACED", "CONFIRMED", at, due, null, null, null, at);

        // Legal rows: waiting with a deadline; finalized, stock not yet confirmed (no deadline); auto-accepted (no
        // deadline, with a promised time); staff-rejected; timed out after the release; saga-rejected (never seen);
        // cancelled while the confirm failed; a later cancel of a seen, undecided order (Q-A).
        acceptanceRow(UUID.randomUUID(), "PLACED", "CONFIRMED", at, due, null, null, null, null);
        acceptanceRow(UUID.randomUUID(), "PLACED", "CONFIRM_SENT", null, null, null, null, null, null);
        UUID accepted = UUID.randomUUID();
        acceptanceRow(accepted, "ACCEPTED", "CONFIRMED", at, null, at, at, null, due);
        acceptanceRow(UUID.randomUUID(), "REJECTED", "RELEASE_SENT", at, due, null, at, "TOO_BUSY", null);
        acceptanceRow(UUID.randomUUID(), "REJECTED", "RELEASED", at, due, null, due, "ACCEPT_TIMEOUT", null);
        acceptanceRow(UUID.randomUUID(), "REJECTED", "RESERVE_REJECTED", null, null, null, null, null, null);
        acceptanceRow(UUID.randomUUID(), "CANCELLED", "RELEASE_SENT", null, null, null, null, null, null);
        acceptanceRow(UUID.randomUUID(), "CANCELLED", "RELEASE_SENT", at, due, null, null, null, null);
        // An accepted order moves on to the later states keeping its acceptance columns.
        assertThat(jdbc.update("UPDATE orders SET status = 'PREPARING' WHERE id = ?", accepted)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM orders")).isEqualTo(8);
    }

    @Test
    @DisplayName("V9: only an EXPIRED checkout may lack its content hash and causation id; with both every status passes")
    void checkoutContentCheck() {
        String insert = "INSERT INTO checkouts (id, customer_id, cart_id, cart_version, status, content_hash, reasons, "
                + "causation_id, created_at, reserve_due_at) "
                + "VALUES (?, ?, ?, 1, ?, CAST(? AS char(64)), '[]', CAST(? AS uuid), now(), now())";
        String hash = "a".repeat(64);
        String causation = UUID.randomUUID().toString();
        for (String status : java.util.List.of("PENDING", "PLACED", "REJECTED", "STALE", "EXPIRED")) {
            for (String[] content : new String[][]{{null, null}, {hash, null}, {null, causation}}) {
                org.assertj.core.api.ThrowableAssert.ThrowingCallable row = () -> jdbc.update(insert, UUID.randomUUID(),
                        UUID.randomUUID(), UUID.randomUUID(), status, content[0], content[1]);
                if (status.equals("EXPIRED")) {
                    org.assertj.core.api.Assertions.assertThatCode(row).doesNotThrowAnyException();
                } else {
                    assertThatThrownBy(row).isInstanceOf(DataIntegrityViolationException.class)
                            .hasMessageContaining("ck_checkouts_content");
                }
            }
            assertThat(jdbc.update(insert, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), status, hash,
                    causation)).isEqualTo(1);
        }
    }

    @Test
    @DisplayName("V10: a fee is 0 or more, and one row per customer, store, fee and currency (25000 = 25000.0000)")
    void deliveryQuotes() {
        String insert = "INSERT INTO delivery_quotes (id, customer_id, merchant_id, store_id, fee, currency, quoted_at) "
                + "VALUES (?, ?, ?, ?, CAST(? AS numeric), ?, now())";
        UUID customer = UUID.randomUUID();
        UUID merchant = UUID.randomUUID();
        UUID store = UUID.randomUUID();
        assertThatThrownBy(() -> jdbc.update(insert, UUID.randomUUID(), customer, merchant, store, "-0.01", "USD"))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("ck_delivery_quotes_fee");
        assertThat(jdbc.update(insert, UUID.randomUUID(), customer, merchant, store, "0", "VND")).isEqualTo(1);
        assertThat(jdbc.update(insert, UUID.randomUUID(), customer, merchant, store, "25000", "VND")).isEqualTo(1);
        assertThat(jdbc.update(insert, UUID.randomUUID(), customer, merchant, store, "25000", "USD")).isEqualTo(1);
        assertThatThrownBy(() -> jdbc.update(insert, UUID.randomUUID(), customer, merchant, store, "25000.0000", "VND"))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("uk_delivery_quotes_shown_fee");
    }

    @Test
    @DisplayName("V11: an order's fee is an amount of 0 or more with its currency, or neither (orders from before)")
    void orderDeliveryFee() {
        String insert = "INSERT INTO orders (id, checkout_id, customer_id, merchant_id, store_id, store_code, local_date, "
                + "status, stock_state, currency, items_total, delivery_quote_id, recipient_name, phone, line1, city, "
                + "country, auto_accept, delivery_fee_amount, delivery_fee_currency, created_at, updated_at) "
                + "SELECT ?, id, customer_id, ?, ?, 'HCM01', DATE '2026-12-26', 'PENDING', 'RESERVE_SENT', 'VND', 1, ?, "
                + "'n', 'p', 'l', 'c', 'VN', false, CAST(? AS numeric), ?, now(), now() FROM checkouts";
        Checkout checkout = Orders.pendingCheckout(UUID.randomUUID(), Orders.now());
        inTx(() -> checkouts.insertIfAbsent(checkout));
        for (String[] fee : new String[][]{{"25000", null}, {null, "VND"}, {"-1", "VND"}}) {
            assertThatThrownBy(() -> jdbc.update(insert, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                    UUID.randomUUID(), fee[0], fee[1])).as(java.util.Arrays.toString(fee))
                    .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("ck_orders_delivery_fee");
        }
        for (String[] fee : new String[][]{{null, null}, {"0", "VND"}, {"25000", "VND"}}) {
            assertThat(jdbc.update(insert, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                    fee[0], fee[1])).isEqualTo(1);
        }
    }
}
