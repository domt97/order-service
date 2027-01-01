package com.dotran.oms.order.infrastructure.persistence;

import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.core.domain.id.OrderId;
import com.dotran.oms.core.exception.NotFoundException;
import com.dotran.oms.order.application.command.order.ListCustomerOrdersCmd;
import com.dotran.oms.order.application.dto.order.CustomerOrderCursor;
import com.dotran.oms.order.application.dto.order.CustomerOrderPage;
import com.dotran.oms.order.application.dto.order.CustomerOrderView;
import com.dotran.oms.order.application.repository.CheckoutRepository;
import com.dotran.oms.order.application.repository.OrderRepository;
import com.dotran.oms.order.application.usecase.order.GetCustomerOrderUseCase;
import com.dotran.oms.order.application.usecase.order.ListCustomerOrdersUseCase;
import com.dotran.oms.order.domain.enums.OrderStatus;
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
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The customer's reads on Postgres, through the use cases: whose orders, which ones, keyset pages with ties, old rows, the index. */
class CustomerOrderViewSqlIT extends PostgresIT {

    @Autowired
    private ListCustomerOrdersUseCase listOrders;
    @Autowired
    private GetCustomerOrderUseCase getOrder;
    @Autowired
    private OrderRepository orders;
    @Autowired
    private CheckoutRepository checkouts;
    @Autowired
    private NamedParameterJdbcTemplate named;

    private final UUID lan = UUID.randomUUID();
    private final UUID minh = UUID.randomUUID();
    private Instant now;

    @BeforeEach
    void clock() {
        now = Orders.now();
    }

    private UUID pending(UUID customer) {
        Checkout c = Orders.pendingCheckout(customer, now);
        checkouts.insertIfAbsent(c);
        Order o = Orders.pending(c.id(), customer, UUID.randomUUID(), UUID.randomUUID(), now,
                Orders.line("TS-M", "10000", 2, "ring the bell"), Orders.line("TS-L", "12000", 1));
        tx.executeWithoutResult(s -> orders.insertAll(List.of(o)));
        return o.id().getValue();
    }

    private UUID placed(UUID customer, Instant placedAt) {
        UUID id = pending(customer);
        jdbc.update("UPDATE orders SET status = 'PLACED', stock_state = 'CONFIRMED', order_seq = 1, order_number = ?, "
                + "placed_at = ?, confirmed_at = ?, accept_due_at = ? WHERE id = ?", "N-" + id, Timestamp.from(placedAt),
                Timestamp.from(placedAt), Timestamp.from(placedAt.plusSeconds(300)), id);
        return id;
    }

    private CustomerOrderView get(UUID customer, UUID order) {
        return getOrder.get(CustomerId.of(customer), OrderId.of(order));
    }

    private List<UUID> pages(UUID customer, int size) {
        List<UUID> seen = new ArrayList<>();
        CustomerOrderCursor after = null;
        do {
            CustomerOrderPage page = listOrders.list(new ListCustomerOrdersCmd(CustomerId.of(customer), size, after));
            assertThat(page.items()).hasSizeLessThanOrEqualTo(size);
            page.items().forEach(v -> seen.add(v.id()));
            after = page.next();
        } while (after != null);
        return seen;
    }

    @Test
    @DisplayName("newest first, ties by id descending, pages of 2 give every order once; another customer's and never placed ones absent")
    void pages() {
        List<UUID> tie = new ArrayList<>(List.of(placed(lan, now), placed(lan, now), placed(lan, now)));
        UUID older = placed(lan, now.minusSeconds(60));
        UUID other = placed(minh, now);
        pending(lan);
        tie.sort(Comparator.comparing(UUID::toString).reversed());
        List<UUID> expected = new ArrayList<>(tie);
        expected.add(older);

        for (int size : new int[]{1, 2, 4, 20}) {
            assertThat(pages(lan, size)).as("pages of " + size).containsExactlyElementsOf(expected);
        }
        assertThat(pages(minh, 2)).containsExactly(other);
        assertThat(pages(UUID.randomUUID(), 2)).isEmpty();
    }

    @Test
    @DisplayName("another customer's order, a never placed one and a missing one are the same 404")
    void scope() {
        UUID lans = placed(lan, now);
        for (UUID id : List.of(lans, pending(minh), UUID.randomUUID())) {
            assertThatThrownBy(() -> get(minh, id)).isInstanceOf(NotFoundException.class).hasMessage("Order not found");
        }
        assertThat(get(lan, lans).customerId()).isEqualTo(lan);
    }

    @Test
    @DisplayName("one order has its lines, notes, money and delivery data; the list has the same without delivery data")
    void content() {
        UUID id = placed(lan, now);
        CustomerOrderView v = get(lan, id);
        assertThat(v.storeName()).isEqualTo("Ben Thanh");
        assertThat(v.placedAt()).isEqualTo(now);
        assertThat(v.acceptDueAt()).isEqualTo(now.plusSeconds(300));
        assertThat(v.reason()).isNull();
        assertThat(v.itemsTotal()).isEqualByComparingTo("32000");
        assertThat(v.deliveryFee()).isEqualByComparingTo("25000");
        assertThat(v.total()).isEqualByComparingTo("57000");
        assertThat(v.delivery()).isEqualTo(Orders.DELIVERY);
        assertThat(v.lines()).extracting(CustomerOrderView.Line::sku).containsExactly("TS-L", "TS-M");
        assertThat(v.lines()).extracting(CustomerOrderView.Line::note).containsExactly(null, "ring the bell");

        CustomerOrderView listed = listOrders.list(new ListCustomerOrdersCmd(CustomerId.of(lan), 10, null)).items().get(0);
        assertThat(listed.delivery()).isNull();
        assertThat(listed.lines()).isEqualTo(v.lines());
    }

    @Test
    @DisplayName("an order from before V11 has no store name, no fee and no total")
    void oldOrder() {
        UUID id = placed(lan, now);
        jdbc.update("UPDATE orders SET store_name = NULL, delivery_fee_amount = NULL, delivery_fee_currency = NULL "
                + "WHERE id = ?", id);
        CustomerOrderView v = get(lan, id);
        assertThat(v.storeName()).isNull();
        assertThat(v.deliveryFee()).isNull();
        assertThat(v.total()).isNull();
        assertThat(v.itemsTotal()).isEqualByComparingTo("32000");
    }

    @Test
    @DisplayName("the reason of a rejected and a cancelled order; cancelled by an instance before V12: the release reason, no time")
    void reasons() {
        UUID rejected = placed(lan, now);
        jdbc.update("UPDATE orders SET status = 'REJECTED', stock_state = 'RELEASED', decided_at = ?, "
                + "reject_reason = 'TOO_BUSY', release_reason = 'STORE_REJECTED' WHERE id = ?", Timestamp.from(now), rejected);
        UUID cancelled = placed(lan, now);
        jdbc.update("UPDATE orders SET status = 'CANCELLED', stock_state = 'RELEASED', accept_due_at = NULL, "
                + "confirmed_at = NULL, cancelled_at = ?, cancel_reason = 'CUSTOMER_CANCELLED', "
                + "release_reason = 'STOCK_NOT_CONFIRMED' WHERE id = ?", Timestamp.from(now), cancelled);
        UUID byOldInstance = placed(lan, now);
        jdbc.update("UPDATE orders SET status = 'CANCELLED', stock_state = 'RELEASED', accept_due_at = NULL, "
                + "confirmed_at = NULL, release_reason = 'STOCK_NOT_CONFIRMED' WHERE id = ?", byOldInstance);

        assertThat(get(lan, rejected).reason()).isEqualTo("TOO_BUSY");
        assertThat(get(lan, cancelled).reason()).isEqualTo("CUSTOMER_CANCELLED");
        assertThat(get(lan, cancelled).cancelledAt()).isEqualTo(now);
        assertThat(get(lan, byOldInstance)).satisfies(v -> {
            assertThat(v.status()).isEqualTo(OrderStatus.CANCELLED);
            assertThat(v.reason()).isEqualTo("STOCK_NOT_CONFIRMED");
            assertThat(v.cancelledAt()).isNull();
        });
    }

    @Test
    // As in StoreOrderViewSqlIT: sequential scans off proves the index matches the query, not that it is picked at volume.
    @DisplayName("the next-page query can use ix_orders_customer_placed, without sorting")
    void index() {
        placed(lan, now);
        List<String> plan = tx.execute(s -> {
            jdbc.execute("ANALYZE orders");
            jdbc.execute("SET LOCAL enable_seqscan = off");
            return named.queryForList("EXPLAIN " + CustomerOrderViewPersistenceAdapter.NEXT, new MapSqlParameterSource()
                    .addValue("customerId", lan).addValue("limit", 11)
                    .addValue("afterKey", OffsetDateTime.ofInstant(now, ZoneOffset.UTC))
                    .addValue("afterId", UUID.randomUUID()), String.class);
        });
        assertThat(String.join("\n", plan)).contains("ix_orders_customer_placed").doesNotContain("Sort");
    }
}
