package com.dotran.oms.order.infrastructure.persistence;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.order.application.command.order.StoreOrderRef;
import com.dotran.oms.order.application.dto.order.StoreOrderCursor;
import com.dotran.oms.order.application.dto.order.StoreOrderList;
import com.dotran.oms.order.application.dto.order.StoreOrderView;
import com.dotran.oms.order.application.repository.CheckoutRepository;
import com.dotran.oms.order.application.repository.OrderRepository;
import com.dotran.oms.order.domain.model.Checkout;
import com.dotran.oms.order.domain.model.Order;
import com.dotran.oms.order.support.Orders;
import com.dotran.oms.order.support.PostgresIT;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** The store's read queries on Postgres: keyset pages with ties, the list predicates, no delivery data, the indexes. */
class StoreOrderViewSqlIT extends PostgresIT {

    @Autowired
    private StoreOrderViewPersistenceAdapter views;
    @Autowired
    private OrderRepository orders;
    @Autowired
    private CheckoutRepository checkouts;
    @Autowired
    private NamedParameterJdbcTemplate named;

    private final UUID customer = UUID.randomUUID();
    private final UUID merchant = UUID.randomUUID();
    private final UUID store = UUID.randomUUID();
    private Instant now;

    @BeforeEach
    void clock() {
        now = Orders.now();
    }

    /** A new order of the store, in its own checkout (one order per store and checkout). */
    private Order order() {
        Checkout c = Orders.pendingCheckout(customer, now);
        checkouts.insertIfAbsent(c);
        Order o = Orders.pending(c.id(), customer, merchant, store, now, Orders.line("TS-M", "10000", 2),
                Orders.line("TS-L", "12000", 1));
        tx.executeWithoutResult(s -> orders.insertAll(List.of(o)));
        return o;
    }

    private UUID awaiting(Instant due) {
        Order o = order();
        jdbc.update("UPDATE orders SET status = 'PLACED', stock_state = 'CONFIRMED', order_seq = 1, order_number = ?, "
                + "confirmed_at = ?, accept_due_at = ? WHERE id = ?", "N-" + o.id().getValue(), Timestamp.from(now),
                Timestamp.from(due), o.id().getValue());
        return o.id().getValue();
    }

    private UUID decided(String status, Instant decidedAt) {
        Order o = order();
        jdbc.update("UPDATE orders SET status = ?, stock_state = ?, order_seq = 1, order_number = ?, "
                + "confirmed_at = ?, accept_due_at = ?, decided_at = ?, "
                + "accepted_at = CAST(? AS timestamptz), reject_reason = CAST(? AS varchar) WHERE id = ?", status,
                "REJECTED".equals(status) ? "RELEASED" : "CONFIRMED",
                "N-" + o.id().getValue(), Timestamp.from(now), Timestamp.from(now.plusSeconds(300)),
                Timestamp.from(decidedAt), "ACCEPTED".equals(status) ? Timestamp.from(decidedAt) : null,
                "REJECTED".equals(status) ? "TOO_BUSY" : null, o.id().getValue());
        return o.id().getValue();
    }

    /** An accepted order that has come to {@code status}, with {@code endedAt} when it ended. */
    private UUID later(String status, Instant acceptedAt, Instant endedAt) {
        UUID id = decided("ACCEPTED", acceptedAt);
        jdbc.update("UPDATE orders SET status = ?, ended_at = CAST(? AS timestamptz) WHERE id = ?", status,
                endedAt == null ? null : Timestamp.from(endedAt), id);
        return id;
    }

    private List<UUID> pages(StoreOrderList list, int size) {
        List<UUID> seen = new ArrayList<>();
        StoreOrderCursor after = null;
        while (true) {
            StoreOrderCursor from = after;
            List<StoreOrderView> rows = inTx(() -> views.list(MerchantId.of(merchant), StoreId.of(store), list, from,
                    size));
            rows.forEach(r -> seen.add(r.id()));
            if (rows.size() < size) {
                return seen;
            }
            after = StoreOrderCursor.after(list, rows.get(rows.size() - 1));
        }
    }

    @Test
    @DisplayName("PLACED: soonest deadline first, ties by id, pages of 2 give every row once; decided and unconfirmed rows absent")
    void awaitingPages() {
        Instant t1 = now.plusSeconds(60);
        Instant t2 = now.plusSeconds(120);
        List<UUID> tie1 = new ArrayList<>(List.of(awaiting(t1), awaiting(t1)));
        List<UUID> tie2 = new ArrayList<>(List.of(awaiting(t2), awaiting(t2)));
        UUID last = awaiting(now.plusSeconds(180));
        decided("ACCEPTED", now);
        order(); // PENDING, never confirmed
        tie1.sort(Comparator.comparing(UUID::toString));
        tie2.sort(Comparator.comparing(UUID::toString));
        List<UUID> expected = new ArrayList<>(tie1);
        expected.addAll(tie2);
        expected.add(last);

        assertThat(pages(StoreOrderList.PLACED, 2)).containsExactlyElementsOf(expected);
        assertThat(pages(StoreOrderList.PLACED, 50)).containsExactlyElementsOf(expected);
    }

    @Test
    @DisplayName("ACCEPTED / REJECTED: latest decision first, ties by id descending, pages of 2; each list holds only its status")
    void decidedPages() {
        Instant t1 = now.minusSeconds(60);
        List<UUID> tie = new ArrayList<>(List.of(decided("ACCEPTED", now), decided("ACCEPTED", now),
                decided("ACCEPTED", now)));
        UUID older = decided("ACCEPTED", t1);
        UUID rejected = decided("REJECTED", now);
        awaiting(now.plusSeconds(60));
        tie.sort(Comparator.comparing(UUID::toString).reversed());
        List<UUID> expected = new ArrayList<>(tie);
        expected.add(older);

        assertThat(pages(StoreOrderList.ACCEPTED, 2)).containsExactlyElementsOf(expected);
        assertThat(pages(StoreOrderList.REJECTED, 2)).containsExactly(rejected);
    }

    @Test
    @DisplayName("OPEN: every accepted order that has not ended, earliest accepted first, ties by id, pages of 2")
    void openPages() {
        Instant t1 = now.minusSeconds(60);
        List<UUID> tie = new ArrayList<>(List.of(later("PREPARING", now, null), later("READY", now, null),
                later("DELIVERING", now, null)));
        UUID first = decided("ACCEPTED", t1);
        awaiting(now.plusSeconds(60));
        for (String ended : List.of("DELIVERED", "COMPLETED", "DELIVERY_FAILED", "CANCELLED")) {
            later(ended, t1, now);
        }
        tie.sort(Comparator.comparing(UUID::toString));
        List<UUID> expected = new ArrayList<>(List.of(first));
        expected.addAll(tie);

        assertThat(pages(StoreOrderList.OPEN, 2)).containsExactlyElementsOf(expected);
        assertThat(pages(StoreOrderList.OPEN, 50)).containsExactlyElementsOf(expected);
    }

    @Test
    @DisplayName("ENDED: latest first, ties by id descending, pages of 2; not an order that ended before the store could see it")
    void endedPages() {
        Instant t1 = now.minusSeconds(60);
        List<UUID> tie = new ArrayList<>(List.of(later("DELIVERED", t1, now), later("COMPLETED", t1, now),
                later("CANCELLED", t1, now)));
        UUID older = later("DELIVERY_FAILED", now, t1);
        UUID rejected = decided("REJECTED", now);
        jdbc.update("UPDATE orders SET ended_at = ? WHERE id = ?", Timestamp.from(t1.minusSeconds(1)), rejected);
        UUID unseen = later("CANCELLED", t1, now);
        jdbc.update("UPDATE orders SET confirmed_at = NULL, decided_at = NULL, accepted_at = NULL WHERE id = ?", unseen);
        later("READY", now, null);
        awaiting(now.plusSeconds(60));
        tie.sort(Comparator.comparing(UUID::toString).reversed());
        List<UUID> expected = new ArrayList<>(tie);
        expected.addAll(List.of(older, rejected));

        assertThat(pages(StoreOrderList.ENDED, 2)).containsExactlyElementsOf(expected);
        assertThat(pages(StoreOrderList.ENDED, 50)).containsExactlyElementsOf(expected);
    }

    @Test
    @DisplayName("detail reads the lines and no delivery column; a never-confirmed order is not found")
    void detail() {
        UUID id = awaiting(now.plusSeconds(60));
        Order hidden = order();
        StoreOrderView v = inTx(() -> views.find(new StoreOrderRef(MerchantId.of(merchant), StoreId.of(store),
                com.dotran.oms.core.domain.id.OrderId.of(id)))).orElseThrow();
        assertThat(v.lines()).extracting(StoreOrderView.Line::sku).containsExactly("TS-L", "TS-M");
        assertThat(v.toString()).doesNotContain(Orders.DELIVERY.phone(), Orders.DELIVERY.recipientName(),
                Orders.DELIVERY.line1());
        assertThat(inTx(() -> views.find(new StoreOrderRef(MerchantId.of(merchant), StoreId.of(store),
                hidden.id())))).isEmpty();
    }

    @Test
    // Sequential scans are switched off: on a few test rows the planner would scan the table. This proves the partial
    // indexes match the queries (predicates and order), not that the planner picks them at production volume.
    @DisplayName("the next-page queries can use the V4 and V13 partial indexes (sequential scans off)")
    void indexes() {
        awaiting(now.plusSeconds(60));
        decided("ACCEPTED", now);
        MapSqlParameterSource p = new MapSqlParameterSource().addValue("merchantId", merchant)
                .addValue("storeId", store).addValue("limit", 21)
                .addValue("afterKey", java.time.OffsetDateTime.ofInstant(now, java.time.ZoneOffset.UTC))
                .addValue("afterId", UUID.randomUUID()).addValue("status", "ACCEPTED");
        assertThat(plan(StoreOrderViewPersistenceAdapter.AWAITING_NEXT, p)).contains("ix_orders_store_awaiting");
        assertThat(plan(StoreOrderViewPersistenceAdapter.DECIDED_NEXT, p)).contains("ix_orders_store_decided");
        assertThat(plan(StoreOrderViewPersistenceAdapter.OPEN_NEXT, p)).contains("ix_orders_store_open");
        assertThat(plan(StoreOrderViewPersistenceAdapter.ENDED_NEXT, p)).contains("ix_orders_store_ended");
    }

    private String plan(String sql, MapSqlParameterSource params) {
        List<String> lines = tx.execute(s -> {
            jdbc.execute("ANALYZE orders"); // otherwise the plan depends on when autoanalyze ran
            jdbc.execute("SET LOCAL enable_seqscan = off");
            return named.queryForList("EXPLAIN " + sql, params, String.class);
        });
        return String.join("\n", lines);
    }
}
