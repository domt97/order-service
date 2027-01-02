package com.dotran.oms.order.infrastructure.persistence;

import com.dotran.oms.order.support.PostgresIT;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

import java.time.OffsetDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class DeliverySqlIT extends PostgresIT {

    private String plan(String sql) {
        return tx.execute(s -> {
            jdbc.execute("ANALYZE orders, deliveries"); // otherwise the plan depends on when autoanalyze ran
            return String.join("\n", new NamedParameterJdbcTemplate(jdbc).queryForList("EXPLAIN " + sql,
                    new MapSqlParameterSource("now", OffsetDateTime.now()).addValue("leaseUntil", OffsetDateTime.now())
                            .addValue("limit", 50), String.class));
        });
    }

    /** Orders that ended long ago, all booked: what the job must not read every 5 seconds. */
    private void endedOrders(int count) {
        UUID checkout = UUID.randomUUID();
        jdbc.update("INSERT INTO checkouts (id, customer_id, cart_id, cart_version, status, content_hash, causation_id, "
                + "created_at, reserve_due_at) VALUES (?, ?, ?, 1, 'PLACED', repeat('a', 64), ?, now(), now())", checkout,
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        jdbc.update("INSERT INTO orders (id, checkout_id, customer_id, merchant_id, store_id, store_code, local_date, "
                + "order_seq, order_number, status, stock_state, currency, items_total, delivery_quote_id, recipient_name, "
                + "phone, line1, city, country, placed_at, created_at, updated_at, confirmed_at, accepted_at, decided_at, "
                + "ended_at) SELECT gen_random_uuid(), ?, gen_random_uuid(), gen_random_uuid(), gen_random_uuid(), 'HCM01', "
                + "DATE '2027-01-02', n, 'N-' || n, 'DELIVERED', 'CONFIRMED', 'VND', 0, gen_random_uuid(), 'r', 'p', 'l', "
                + "'c', 'VN', now(), now(), now(), now(), now(), now(), now() FROM generate_series(1, ?) n", checkout, count);
        jdbc.update("INSERT INTO deliveries (order_id, merchant_id, state, cash_amount, currency, created_at, updated_at) "
                + "SELECT id, merchant_id, 'BOOKED', 0, 'VND', now(), now() FROM orders");
    }

    @Test
    @DisplayName("with 3,000 ended orders the planner finds open orders and due deliveries through their partial indexes, never by a scan of orders")
    void indexes() {
        endedOrders(3000);
        assertThat(plan(DeliveryPersistenceAdapter.INSERT_MISSING)).contains("ix_orders_store_open")
                .doesNotContain("Seq Scan on orders");
        assertThat(plan(DeliveryPersistenceAdapter.CLAIM_BOOKING)).contains("ix_deliveries_next")
                .doesNotContain("Seq Scan");
        assertThat(plan(DeliveryPersistenceAdapter.OLDEST)).contains("ix_orders_store_open", "ix_deliveries_next")
                .doesNotContain("Seq Scan");
    }
}
