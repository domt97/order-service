package com.dotran.oms.order.application.service.order;

import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.exception.NotFoundException;
import com.dotran.oms.order.application.command.order.ListStoreOrdersCmd;
import com.dotran.oms.order.application.command.order.StoreOrderRef;
import com.dotran.oms.order.application.command.order.CancelOrderCmd;
import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.order.application.dto.order.StoreOrderList;
import com.dotran.oms.order.application.dto.order.StoreOrderView;
import com.dotran.oms.order.application.metrics.SagaMetrics.FailureKind;
import com.dotran.oms.order.application.service.checkout.CheckoutTransactions;
import com.dotran.oms.order.application.support.DbFailures;
import com.dotran.oms.order.application.usecase.order.AcceptOrderUseCase;
import com.dotran.oms.order.application.usecase.order.AdvanceOrderUseCase;
import com.dotran.oms.order.application.usecase.order.CancelOrderUseCase;
import com.dotran.oms.order.application.usecase.order.GetStoreOrderUseCase;
import com.dotran.oms.order.application.usecase.order.ListStoreOrdersUseCase;
import com.dotran.oms.order.application.usecase.order.RejectOrderUseCase;
import com.dotran.oms.order.domain.enums.OrderStatus;
import com.dotran.oms.order.domain.enums.PreparationStep;
import com.dotran.oms.order.domain.enums.StoreRejectReason;
import com.dotran.oms.order.domain.exception.StoreDecisionException;
import com.dotran.oms.order.domain.model.Order;
import com.dotran.oms.order.domain.valueobject.Acceptance;
import com.dotran.oms.order.infrastructure.message.StockReplyConsumers;
import com.dotran.oms.order.support.ContractSchemaFiles;
import com.dotran.oms.order.support.PostgresIT;
import com.dotran.oms.order.support.Sagas;
import com.dotran.oms.order.support.Sagas.Placed;
import com.dotran.oms.order.support.WalSlot;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

/**
 * The store's use cases on Postgres: accept, reject with its Release (as Debezium reads it), the deadline, the lists,
 * and every order the store must not see (404, nothing written).
 */
class StoreOrderIT extends PostgresIT {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Autowired
    private StockReplyConsumers consumers;
    @Autowired
    private CheckoutTransactions transactions;
    @Autowired
    private ListStoreOrdersUseCase listOrders;
    @Autowired
    private GetStoreOrderUseCase getOrder;
    @Autowired
    private AcceptOrderUseCase acceptOrder;
    @Autowired
    private RejectOrderUseCase rejectOrder;
    @Autowired
    private AdvanceOrderUseCase advanceOrder;
    @Autowired
    private CancelOrderUseCase cancelOrder;
    @Autowired
    private MeterRegistry registry;
    @Autowired
    private DataSource dataSource;

    private WalSlot wal;
    private final UUID customer = UUID.randomUUID();
    private final UUID merchant = UUID.randomUUID();
    private final UUID storeA = UUID.randomUUID();
    private final UUID storeB = UUID.randomUUID();
    private Placed placed;
    /** Waiting for store A: PLACED/CONFIRMED with a deadline. */
    private Order a;
    /** Store B's order: PLACED/CONFIRM_SENT, its stock not confirmed yet. */
    private Order b;

    @BeforeEach
    void setUp() throws Exception {
        placed = Sagas.place(transactions, customer, merchant, store -> Acceptance.snapshot(false, 20), storeA, storeB);
        a = placed.order(storeA);
        b = placed.order(storeB);
        Sagas.deliver(consumers, Sagas.reserved(a));
        Sagas.deliver(consumers, Sagas.reserved(b));
        Sagas.deliver(consumers, Sagas.confirmed(a));
        wal = WalSlot.create(jdbc, "order_store_it"); // only what the store's actions write
    }

    @AfterEach
    void dropSlot() {
        wal.drop();
    }

    private List<JsonNode> outbox() throws Exception {
        List<JsonNode> out = new ArrayList<>();
        for (WalSlot.Change c : wal.changes()) {
            if (c.isOutbox() && "INSERT".equals(c.op())) {
                out.add(JSON.readTree(c.payload()));
            }
        }
        return out;
    }

    private StoreOrderRef ref(Order o) {
        return new StoreOrderRef(o.merchantId(), o.storeId(), o.id());
    }

    private String status(Order o) {
        return jdbc.queryForObject("SELECT status || '/' || stock_state FROM orders WHERE id = ?", String.class,
                o.id().getValue());
    }

    private int slots(UUID store) {
        return count("SELECT placed_count FROM store_day_counters WHERE store_id = ?", store);
    }

    private int history() {
        return count("SELECT count(*) FROM order_transitions");
    }

    private List<UUID> list(UUID store, StoreOrderList list) {
        return listOrders.list(new ListStoreOrdersCmd(MerchantId.of(merchant), StoreId.of(store), list, 50, null, ownerOf(MerchantId.of(merchant))))
                .items().stream().map(StoreOrderView::id).toList();
    }

    private double counter(String name, String... tags) {
        var c = registry.find(name).tags(tags).counter();
        return c == null ? 0 : c.count();
    }

    @Test
    @DisplayName("accept: ACCEPTED/CONFIRMED, decided, ready = accepted + 20 min, one STORE/STORE_ACCEPT row, no message, slot kept; repeat 200; reject then 409 ORDER_ACCEPTED")
    void accept() throws Exception {
        assertThat(list(storeA, StoreOrderList.PLACED)).containsExactly(a.id().getValue());
        double accepted = counter("order.saga.acceptance.accepted", "actor", "STORE");

        StoreOrderView v = acceptOrder.accept(ref(a), ownerOf(ref(a)));

        assertThat(v.status()).isEqualTo(OrderStatus.ACCEPTED);
        assertThat(v.promisedReadyAt()).isEqualTo(v.acceptedAt().plusSeconds(1200));
        assertThat(status(a)).isEqualTo("ACCEPTED/CONFIRMED");
        assertThat(jdbc.queryForObject("SELECT decided_at = accepted_at AND accept_due_at > accepted_at FROM orders "
                + "WHERE id = ?", Boolean.class, a.id().getValue())).isTrue();
        assertThat(count("SELECT count(*) FROM order_transitions WHERE order_id = ? AND from_status = 'PLACED' AND "
                + "to_status = 'ACCEPTED' AND actor = 'STORE' AND reason = 'STORE_ACCEPT'", a.id().getValue()))
                .isEqualTo(1);
        assertThat(outbox()).isEmpty();
        assertThat(slots(storeA)).isEqualTo(1);
        assertThat(counter("order.saga.acceptance.accepted", "actor", "STORE")).isEqualTo(accepted + 1);
        assertThat(list(storeA, StoreOrderList.PLACED)).isEmpty();
        assertThat(list(storeA, StoreOrderList.ACCEPTED)).containsExactly(a.id().getValue());

        int rows = history();
        assertThat(acceptOrder.accept(ref(a), ownerOf(ref(a))).status()).isEqualTo(OrderStatus.ACCEPTED);
        assertThatThrownBy(() -> rejectOrder.reject(ref(a), "TOO_BUSY", ownerOf(ref(a)))).isInstanceOf(StoreDecisionException.class)
                .extracting("code").isEqualTo("ORDER_ACCEPTED");
        assertThat(history()).isEqualTo(rows);
        assertThat(outbox()).isEmpty();
        assertThat(counter("order.saga.acceptance.accepted", "actor", "STORE")).isEqualTo(accepted + 1);
    }

    @Test
    @DisplayName("reject: REJECTED/RELEASE_SENT, one Release (restock, STORE_REJECTED, valid), slot back once; repeat keeps the code; Released → RELEASED with no new history row; accept 409")
    void reject() throws Exception {
        double missed = counter("order.saga.counter.giveback.missed");
        StoreOrderView v = rejectOrder.reject(ref(a), "OUT_OF_STOCK", ownerOf(ref(a)));

        assertThat(v.status()).isEqualTo(OrderStatus.REJECTED);
        assertThat(v.rejectReason()).isEqualTo(StoreRejectReason.OUT_OF_STOCK);
        assertThat(status(a)).isEqualTo("REJECTED/RELEASE_SENT");
        assertThat(jdbc.queryForObject("SELECT stock_due_at IS NOT NULL AND stock_attempts = 0 AND release_restock "
                + "AND release_reason = 'STORE_REJECTED' AND decided_at IS NOT NULL AND accepted_at IS NULL FROM orders "
                + "WHERE id = ?", Boolean.class, a.id().getValue())).isTrue();
        assertThat(count("SELECT count(*) FROM order_transitions WHERE order_id = ? AND to_status = 'REJECTED' AND "
                + "actor = 'STORE' AND reason = 'OUT_OF_STOCK'", a.id().getValue())).isEqualTo(1);
        assertThat(outbox()).singleElement().satisfies(release -> {
            assertThat(ContractSchemaFiles.validate("ReleaseStockReservation", release)).isEmpty();
            assertThat(release.get("orderId").asText()).isEqualTo(a.id().getValue().toString());
            assertThat(release.get("restock").asBoolean()).isTrue();
            assertThat(release.get("reason").asText()).isEqualTo("STORE_REJECTED");
        });
        assertThat(slots(storeA)).isZero();
        assertThat(counter("order.saga.counter.giveback.missed")).isEqualTo(missed);
        assertThat(list(storeA, StoreOrderList.REJECTED)).containsExactly(a.id().getValue());
        assertThat(list(storeA, StoreOrderList.ENDED)).containsExactly(a.id().getValue());
        assertThat(v.endedAt()).isNotNull();

        int rows = history();
        assertThat(rejectOrder.reject(ref(a), "OTHER", ownerOf(ref(a))).rejectReason()).isEqualTo(StoreRejectReason.OUT_OF_STOCK);
        assertThat(outbox()).isEmpty();
        assertThat(slots(storeA)).isZero();

        Sagas.deliver(consumers, Sagas.released(a));
        assertThat(status(a)).isEqualTo("REJECTED/RELEASED");
        assertThat(history()).isEqualTo(rows);
        assertThat(getOrder.get(ref(a), ownerOf(ref(a))).rejectReason()).isEqualTo(StoreRejectReason.OUT_OF_STOCK);
        assertThatThrownBy(() -> acceptOrder.accept(ref(a), ownerOf(ref(a)))).extracting("code").isEqualTo("ORDER_REJECTED");
    }

    @Test
    @DisplayName("past the deadline: accept 409 ACCEPT_WINDOW_CLOSED and nothing written; staff may still reject")
    void deadlinePassed() throws Exception {
        jdbc.update("UPDATE orders SET accept_due_at = now() - INTERVAL '1 second' WHERE id = ?", a.id().getValue());
        int rows = history();
        assertThatThrownBy(() -> acceptOrder.accept(ref(a), ownerOf(ref(a)))).isInstanceOf(StoreDecisionException.class)
                .extracting("code").isEqualTo("ACCEPT_WINDOW_CLOSED");
        assertThat(status(a)).isEqualTo("PLACED/CONFIRMED");
        assertThat(history()).isEqualTo(rows);
        assertThat(outbox()).isEmpty();

        assertThat(rejectOrder.reject(ref(a), "STORE_CLOSING", ownerOf(ref(a))).rejectReason())
                .isEqualTo(StoreRejectReason.STORE_CLOSING);
        assertThat(outbox()).hasSize(1);
    }

    @Test
    @DisplayName("not visible: stock not confirmed yet, cancelled for ConfirmationFailed, or rejected with the checkout: in no list, 404 for read, accept and reject, nothing written")
    void notVisible() throws Exception {
        UUID storeC = UUID.randomUUID();
        UUID storeD = UUID.randomUUID();
        Placed rejected = Sagas.place(transactions, customer, merchant, storeC, storeD);
        Sagas.deliver(consumers, Sagas.reserved(rejected.order(storeC)));
        Sagas.deliver(consumers, Sagas.rejected(rejected.order(storeD), null, "INSUFFICIENT_STOCK"));
        Order checkoutRejected = rejected.order(storeC);
        assertThat(status(checkoutRejected)).isEqualTo("REJECTED/RELEASE_SENT");
        assertThat(status(b)).isEqualTo("PLACED/CONFIRM_SENT");
        outbox();

        check(b, storeB);
        check(checkoutRejected, storeC);

        Sagas.deliver(consumers, Sagas.confirmationFailed(b, "ORDER_CLOSED"));
        assertThat(status(b)).isEqualTo("CANCELLED/RELEASE_SENT");
        outbox();
        check(b, storeB);
    }

    private void check(Order hidden, UUID store) throws Exception {
        String before = status(hidden);
        int rows = history();
        int slots = slots(store);
        for (StoreOrderList list : StoreOrderList.values()) {
            assertThat(list(store, list)).as(list.name()).doesNotContain(hidden.id().getValue());
        }
        assertThatThrownBy(() -> getOrder.get(ref(hidden), ownerOf(ref(hidden)))).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> acceptOrder.accept(ref(hidden), ownerOf(ref(hidden)))).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> rejectOrder.reject(ref(hidden), "OTHER", ownerOf(ref(hidden)))).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> advanceOrder.advance(ref(hidden), PreparationStep.READY, ownerOf(ref(hidden))))
                .isInstanceOf(NotFoundException.class);
        assertThat(status(hidden)).isEqualTo(before);
        assertThat(history()).isEqualTo(rows);
        assertThat(slots(store)).isEqualTo(slots);
        assertThat(outbox()).isEmpty();
        assertThat(jdbc.queryForObject("SELECT decided_at IS NULL AND ended_at IS NULL FROM orders WHERE id = ?", Boolean.class,
                hidden.id().getValue())).isTrue();
    }

    @Test
    @DisplayName("an auto-accepted order is in the store's ACCEPTED list, never in PLACED")
    void autoAcceptedListed() throws Exception {
        UUID storeE = UUID.randomUUID();
        Placed auto = Sagas.place(transactions, customer, merchant, store -> Acceptance.snapshot(true, null), storeE);
        Order e = auto.order(storeE);
        Sagas.deliver(consumers, Sagas.reserved(e));
        Sagas.deliver(consumers, Sagas.confirmed(e));
        assertThat(list(storeE, StoreOrderList.ACCEPTED)).containsExactly(e.id().getValue());
        assertThat(list(storeE, StoreOrderList.PLACED)).isEmpty();
        assertThat(getOrder.get(ref(e), ownerOf(ref(e))).promisedReadyAt()).isNull();
    }

    @Test
    @DisplayName("the row locked by another transaction: the accept gives up after the 2 s lock timeout with a TRANSIENT failure (→ 503), nothing written")
    void lockedRow() throws Exception {
        try (Connection other = dataSource.getConnection()) {
            other.setAutoCommit(false);
            try (Statement st = other.createStatement()) {
                st.execute("SELECT id FROM orders WHERE id = '" + a.id().getValue() + "' FOR UPDATE");
                Throwable failure = catchThrowable(() -> acceptOrder.accept(ref(a), ownerOf(ref(a))));
                assertThat(failure).isNotNull();
                assertThat(DbFailures.kind(failure)).as(DbFailures.describe(failure)).isEqualTo(FailureKind.TRANSIENT);
                assertThat(DbFailures.describe(failure)).contains("55P03");
            } finally {
                other.rollback();
            }
        }
        assertThat(status(a)).isEqualTo("PLACED/CONFIRMED");
        assertThat(outbox()).isEmpty();
    }

    @Test
    @DisplayName("history: a staff accept and a staff reject name the user (actor_user_id); placement and saga rows name none")
    void actorUser() throws Exception {
        acceptOrder.accept(ref(a), ownerOf(ref(a)));
        Sagas.deliver(consumers, Sagas.confirmed(b));
        UserId hoa = UserId.of("kc-hoa");
        grantAccess(hoa.getValue(), merchant, "STAFF", false, true, storeB);
        rejectOrder.reject(ref(b), "TOO_BUSY", hoa);

        assertThat(jdbc.queryForObject("SELECT actor_user_id FROM order_transitions WHERE order_id = ? "
                + "AND to_status = 'ACCEPTED'", String.class, a.id().getValue())).isEqualTo(OWNER.getValue());
        assertThat(jdbc.queryForObject("SELECT actor_user_id FROM order_transitions WHERE order_id = ? "
                + "AND to_status = 'REJECTED'", String.class, b.id().getValue())).isEqualTo("kc-hoa");
        assertThat(count("SELECT count(*) FROM order_transitions WHERE actor <> 'STORE' AND actor_user_id IS NOT NULL"))
                .isZero();
        assertThat(count("SELECT count(*) FROM order_transitions WHERE actor = 'SYSTEM'")).isPositive();
    }

    @Test
    @DisplayName("preparing, then ready: each with its time, one history row with the user, no message, slot kept, in the list OPEN; repeats and a late accept change nothing")
    void preparation() throws Exception {
        assertThatThrownBy(() -> advanceOrder.advance(ref(a), PreparationStep.PREPARING, ownerOf(ref(a))))
                .extracting("code").isEqualTo("ORDER_NOT_ACCEPTED");
        acceptOrder.accept(ref(a), ownerOf(ref(a)));

        StoreOrderView preparing = advanceOrder.advance(ref(a), PreparationStep.PREPARING, ownerOf(ref(a)));
        assertThat(preparing.status()).isEqualTo(OrderStatus.PREPARING);
        assertThat(preparing.preparingAt()).isNotNull();
        assertThat(preparing.readyAt()).isNull();
        StoreOrderView ready = advanceOrder.advance(ref(a), PreparationStep.READY, ownerOf(ref(a)));
        assertThat(ready.preparingAt()).isEqualTo(preparing.preparingAt());
        assertThat(ready.readyAt()).isNotNull();
        assertThat(ready.acceptedAt()).isNotNull();
        assertThat(ready.endedAt()).isNull();
        assertThat(status(a)).isEqualTo("READY/CONFIRMED");
        assertThat(jdbc.queryForList("SELECT from_status || '>' || to_status || ' ' || actor || ' ' || reason || ' ' || actor_user_id "
                + "FROM order_transitions WHERE order_id = ? AND from_status IN ('ACCEPTED', 'PREPARING') ORDER BY id",
                String.class, a.id().getValue())).containsExactly(
                "ACCEPTED>PREPARING STORE STORE_PREPARING " + OWNER.getValue(), "PREPARING>READY STORE STORE_READY " + OWNER.getValue());
        assertThat(list(storeA, StoreOrderList.OPEN)).containsExactly(a.id().getValue());
        assertThat(list(storeA, StoreOrderList.ACCEPTED)).isEmpty();
        assertThat(list(storeA, StoreOrderList.ENDED)).isEmpty();

        int rows = history();
        assertThat(advanceOrder.advance(ref(a), PreparationStep.PREPARING, ownerOf(ref(a))).status()).isEqualTo(OrderStatus.READY);
        assertThat(advanceOrder.advance(ref(a), PreparationStep.READY, ownerOf(ref(a))).readyAt()).isEqualTo(ready.readyAt());
        assertThat(acceptOrder.accept(ref(a), ownerOf(ref(a))).status()).isEqualTo(OrderStatus.READY);
        assertThatThrownBy(() -> rejectOrder.reject(ref(a), "OTHER", ownerOf(ref(a)))).extracting("code").isEqualTo("ORDER_ACCEPTED");
        assertThat(history()).isEqualTo(rows);
        assertThat(outbox()).isEmpty();
        assertThat(slots(storeA)).isEqualTo(1);
    }

    @Test
    @DisplayName("an order its customer cancelled after the store could see it: in the list ENDED with its reason; no step any more")
    void cancelledByCustomer() {
        cancelOrder.cancel(new CancelOrderCmd(CustomerId.of(customer), CustomerId.of(customer), a.id()));
        assertThat(list(storeA, StoreOrderList.ENDED)).containsExactly(a.id().getValue());
        StoreOrderView v = getOrder.get(ref(a), ownerOf(ref(a)));
        assertThat(v.cancelReason()).isEqualTo("CUSTOMER_CANCELLED");
        assertThat(v.endedAt()).isNotNull();
        assertThatThrownBy(() -> advanceOrder.advance(ref(a), PreparationStep.READY, ownerOf(ref(a))))
                .extracting("code").isEqualTo("ORDER_CANCELLED");
    }
}
