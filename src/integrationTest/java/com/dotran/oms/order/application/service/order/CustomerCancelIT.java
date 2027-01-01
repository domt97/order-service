package com.dotran.oms.order.application.service.order;

import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.core.domain.id.OrderId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.exception.NotFoundException;
import com.dotran.oms.order.application.command.order.CancelOrderCmd;
import com.dotran.oms.order.application.command.order.StoreOrderRef;
import com.dotran.oms.order.application.dto.order.CustomerOrderView;
import com.dotran.oms.order.application.repository.CustomerOrderViewRepository;
import com.dotran.oms.order.application.service.checkout.CheckoutTransactions;
import com.dotran.oms.order.application.service.stock.StockSagaTransactions;
import com.dotran.oms.order.application.usecase.order.AcceptOrderUseCase;
import com.dotran.oms.order.application.usecase.order.CancelOrderUseCase;
import com.dotran.oms.order.application.usecase.order.RejectOrderUseCase;
import com.dotran.oms.order.application.usecase.order.RejectOverdueOrdersUseCase;
import com.dotran.oms.order.domain.enums.OrderStatus;
import com.dotran.oms.order.domain.enums.StockState;
import com.dotran.oms.order.domain.exception.CustomerCancelException;
import com.dotran.oms.order.domain.exception.StoreDecisionException;
import com.dotran.oms.order.domain.model.Order;
import com.dotran.oms.order.domain.valueobject.Acceptance;
import com.dotran.oms.order.infrastructure.message.StockReplyConsumers;
import com.dotran.oms.order.support.ContractSchemaFiles;
import com.dotran.oms.order.support.PostgresIT;
import com.dotran.oms.order.support.Sagas;
import com.dotran.oms.order.support.WalSlot;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The customer's cancel on Postgres (BR-ORD-09): every state, inventory's answer afterwards, and each race in both orders
 * with the first side held open until the second waits for its row lock. Whatever happens: one end state, the daily slot
 * back once, one Release (as Debezium would read it).
 */
class CustomerCancelIT extends PostgresIT {

    /**
     * Other orders the store has counted that day. Without them the count would stop at 0 and a slot given back twice would
     * look like once.
     */
    private static final int OTHERS = 4;

    @Autowired
    private StockReplyConsumers consumers;
    @Autowired
    private CheckoutTransactions checkouts;
    @Autowired
    private StockSagaTransactions saga;
    @Autowired
    private CustomerOrderViewRepository views;
    @Autowired
    private CancelOrderUseCase cancelOrder;
    @Autowired
    private AcceptOrderUseCase acceptOrder;
    @Autowired
    private RejectOrderUseCase rejectOrder;
    @Autowired
    private RejectOverdueOrdersUseCase deadlineJob;

    private final ExecutorService other = Executors.newSingleThreadExecutor();
    private final UUID lan = UUID.randomUUID();
    private final UUID merchant = UUID.randomUUID();
    private final UUID store = UUID.randomUUID();
    private WalSlot wal;

    @BeforeEach
    void slot() {
        wal = WalSlot.create(jdbc, "order_customer_cancel_it");
    }

    @AfterEach
    void drop() {
        other.shutdownNow();
        wal.drop();
    }

    /** Placed, the Confirm sent and not answered. */
    private Order unanswered(Acceptance acceptance) throws Exception {
        Order o = Sagas.place(checkouts, lan, merchant, s -> acceptance, store).order(store);
        if (slots() == 1 - OTHERS) { // the first order of the test
            jdbc.update("UPDATE store_day_counters SET placed_count = placed_count + ? WHERE store_id = ?", OTHERS, store);
        }
        Sagas.deliver(consumers, Sagas.reserved(o));
        wal.changes();
        return o;
    }

    /** Waiting for its store. */
    private Order waiting() throws Exception {
        Order o = unanswered(Acceptance.manual());
        Sagas.deliver(consumers, Sagas.confirmed(o));
        wal.changes();
        return o;
    }

    private CustomerOrderView cancel(Order o) {
        return cancelOrder.cancel(new CancelOrderCmd(o.customerId(), o.customerId(), o.id()));
    }

    private static StoreOrderRef ref(Order o) {
        return new StoreOrderRef(o.merchantId(), o.storeId(), o.id());
    }

    private String state(Order o) {
        return jdbc.queryForObject("SELECT status || '/' || stock_state FROM orders WHERE id = ?", String.class,
                o.id().getValue());
    }

    /** The slots this test's orders hold; below 0 when one was given back twice. */
    private int slots() {
        return count("SELECT placed_count FROM store_day_counters WHERE store_id = ?", store) - OTHERS;
    }

    /** The commands committed since the last look: type and payload. */
    private List<String> sent() {
        return wal.changes().stream().filter(c -> c.isOutbox() && "INSERT".equals(c.op())).map(c -> {
            String type = c.data().replaceAll("(?s).*event_type\\[character varying]:'([A-Za-z]+)'.*", "$1");
            if (type.equals("ReleaseStockReservation")) {
                assertThat(c.payload()).containsPattern("\"reason\": ?\"CUSTOMER_CANCELLED\"")
                        .containsPattern("\"restock\": ?true");
                try {
                    assertThat(ContractSchemaFiles.validate(type, new ObjectMapper().readTree(c.payload()))).isEmpty();
                } catch (JsonProcessingException e) {
                    throw new IllegalStateException(e);
                }
            }
            return type;
        }).toList();
    }

    private void cancelledByCustomer(Order o, String stock) {
        assertThat(state(o)).isEqualTo("CANCELLED/" + stock);
        assertThat(count("SELECT count(*) FROM orders o JOIN order_transitions t ON t.order_id = o.id AND t.to_status = "
                + "'CANCELLED' WHERE o.id = ? AND t.from_status = 'PLACED' AND t.actor = 'CUSTOMER' AND t.reason = "
                + "'CUSTOMER_CANCELLED' AND t.actor_user_id IS NULL AND o.cancelled_at = t.at AND o.cancel_reason = "
                + "'CUSTOMER_CANCELLED' AND o.decided_at IS NULL", o.id().getValue())).isEqualTo(1);
        assertThat(slots()).isZero();
    }

    /**
     * {@code first} runs in an open transaction, {@code second} starts and must wait for a lock of it; then {@code first}
     * commits. Returns what {@code second} answered or threw.
     */
    private Object race(Callable<?> first, Callable<?> second) throws Exception {
        Future<Object> waiting = tx.execute(s -> {
            try {
                first.call();
                Future<Object> f = other.submit(() -> {
                    try {
                        return second.call();
                    } catch (RuntimeException e) {
                        return e;
                    }
                });
                long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(1500); // the second's lock timeout is 2 s
                while (count("SELECT count(*) FROM pg_locks WHERE NOT granted") == 0) {
                    assertThat(f.isDone()).as("the second did not wait").isFalse();
                    assertThat(System.nanoTime()).as("the second never waited").isLessThan(end);
                    Thread.sleep(5);
                }
                return f;
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        return waiting.get(20, TimeUnit.SECONDS);
    }

    private Callable<?> reply(String json) {
        return () -> {
            Sagas.deliver(consumers, json);
            return "delivered";
        };
    }

    @Test
    @DisplayName("waiting for the store: cancelled, slot back, one Release; again: the same answer, nothing written")
    void waitingForTheStore() throws Exception {
        Order o = waiting();
        CustomerOrderView answer = cancel(o);

        assertThat(answer.status()).isEqualTo(OrderStatus.CANCELLED);
        assertThat(answer.reason()).isEqualTo("CUSTOMER_CANCELLED");
        assertThat(answer.cancelledAt()).isNotNull();
        assertThat(answer.canCancel()).isFalse();
        cancelledByCustomer(o, "RELEASE_SENT");
        assertThat(sent()).containsExactly("ReleaseStockReservation");

        assertThat(cancel(o)).isEqualTo(answer);
        cancelledByCustomer(o, "RELEASE_SENT");
        assertThat(wal.changes()).isEmpty();

        Sagas.deliver(consumers, Sagas.released(o));
        cancelledByCustomer(o, "RELEASED");
    }

    @Test
    @DisplayName("past the deadline, before the job: still cancelled; the job then finds nothing")
    void overdue() throws Exception {
        Order o = waiting();
        jdbc.update("UPDATE orders SET accept_due_at = now() - interval '1 second' WHERE id = ?", o.id().getValue());
        cancel(o);
        deadlineJob.run();
        cancelledByCustomer(o, "RELEASE_SENT");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @DisplayName("stock not answered: cancelled, nothing sent; the re-send asks again; either answer brings one Release, no accept, no second slot")
    void unansweredStock(boolean confirmed) throws Exception {
        Order o = unanswered(new Acceptance(true, 15, null, null, null, null, null)); // a store that accepts by itself
        cancel(o);
        cancelledByCustomer(o, "CONFIRM_SENT");
        assertThat(sent()).isEmpty();

        jdbc.update("UPDATE orders SET stock_due_at = now() - interval '1 second' WHERE id = ?", o.id().getValue());
        assertThat(saga.resendDueBatch(Set.of())).extracting(StockSagaTransactions.Resent::stockState)
                .containsExactly(StockState.CONFIRM_SENT);
        assertThat(sent()).containsExactly("ConfirmStockReservation");

        String answer = confirmed ? Sagas.confirmed(o) : Sagas.confirmationFailed(o, "NOT_RESERVED");
        Sagas.deliver(consumers, answer);
        cancelledByCustomer(o, "RELEASE_SENT");
        assertThat(sent()).containsExactly("ReleaseStockReservation");
        assertThat(count("SELECT count(*) FROM orders WHERE confirmed_at IS NULL AND accepted_at IS NULL")).isEqualTo(1);

        Sagas.deliver(consumers, answer); // repeated
        assertThat(sent()).isEmpty();
        jdbc.update("UPDATE orders SET stock_due_at = now() - interval '1 second' WHERE id = ?", o.id().getValue());
        saga.resendDueBatch(Set.of());
        assertThat(sent()).as("the Release is asked again with its reason").containsExactly("ReleaseStockReservation");
        Sagas.deliver(consumers, Sagas.released(o));
        cancelledByCustomer(o, "RELEASED");
    }

    @Test
    @DisplayName("too late: accepted or rejected → refused, nothing written")
    void tooLate() throws Exception {
        Order accepted = waiting();
        acceptOrder.accept(ref(accepted), ownerOf(ref(accepted)));
        wal.changes();
        assertThatThrownBy(() -> cancel(accepted)).isInstanceOfSatisfying(CustomerCancelException.class,
                e -> assertThat(e.getCode()).isEqualTo("ORDER_ACCEPTED"));
        Order rejected = waiting();
        rejectOrder.reject(ref(rejected), "TOO_BUSY", ownerOf(ref(rejected)));
        wal.changes();
        assertThatThrownBy(() -> cancel(rejected)).isInstanceOfSatisfying(CustomerCancelException.class,
                e -> assertThat(e.getCode()).isEqualTo("ORDER_REJECTED"));
        assertThat(wal.changes()).isEmpty();
        assertThat(slots()).isEqualTo(1);
    }

    @Test
    @DisplayName("canCancel as the customer reads it: true while the store has not accepted, then false")
    void canCancel() throws Exception {
        Order o = unanswered(Acceptance.manual());
        assertThat(read(o).canCancel()).isTrue();
        Sagas.deliver(consumers, Sagas.confirmed(o));
        assertThat(read(o).canCancel()).isTrue();
        acceptOrder.accept(ref(o), ownerOf(ref(o)));
        assertThat(read(o).canCancel()).isFalse();
        Order rejected = waiting();
        rejectOrder.reject(ref(rejected), "TOO_BUSY", ownerOf(ref(rejected)));
        assertThat(read(rejected).canCancel()).isFalse();
    }

    private CustomerOrderView read(Order o) {
        return views.find(o.customerId(), o.id()).orElseThrow();
    }

    @Test
    @DisplayName("another customer's order, one not placed yet and a missing one: 404, nothing written")
    void scope() throws Exception {
        Order lans = waiting();
        Order checking = Sagas.place(checkouts, lan, merchant, store).order(store);
        wal.changes();
        CustomerId minh = CustomerId.of(UUID.randomUUID());
        for (CancelOrderCmd cmd : List.of(new CancelOrderCmd(minh, minh, lans.id()),
                new CancelOrderCmd(checking.customerId(), checking.customerId(), checking.id()),
                new CancelOrderCmd(minh, minh, OrderId.of(UUID.randomUUID())))) {
            assertThatThrownBy(() -> cancelOrder.cancel(cmd)).isInstanceOf(NotFoundException.class)
                    .hasMessage("Order not found");
        }
        assertThat(wal.changes()).isEmpty();
        assertThat(state(lans)).isEqualTo("PLACED/CONFIRMED");
    }

    @Test
    @DisplayName("race with the store's accept: the first wins, the other is told")
    void acceptRace() throws Exception {
        Order a = waiting();
        UserId owner = ownerOf(ref(a));
        assertThat(race(() -> acceptOrder.accept(ref(a), owner), () -> cancel(a)))
                .isInstanceOfSatisfying(CustomerCancelException.class, e -> assertThat(e.getCode()).isEqualTo("ORDER_ACCEPTED"));
        assertThat(state(a)).isEqualTo("ACCEPTED/CONFIRMED");
        assertThat(slots()).isEqualTo(1);
        assertThat(sent()).isEmpty();
        jdbc.update("UPDATE store_day_counters SET placed_count = " + OTHERS);

        Order b = waiting();
        assertThat(race(() -> cancel(b), () -> acceptOrder.accept(ref(b), owner)))
                .isInstanceOfSatisfying(StoreDecisionException.class, e -> assertThat(e.getCode()).isEqualTo("ORDER_NOT_ACCEPTABLE"));
        cancelledByCustomer(b, "RELEASE_SENT");
        assertThat(sent()).containsExactly("ReleaseStockReservation");
    }

    @Test
    @DisplayName("race with the store's reject: the first wins, the other is told; the slot back once")
    void rejectRace() throws Exception {
        Order a = waiting();
        UserId owner = ownerOf(ref(a));
        assertThat(race(() -> rejectOrder.reject(ref(a), "TOO_BUSY", owner), () -> cancel(a)))
                .isInstanceOfSatisfying(CustomerCancelException.class, e -> assertThat(e.getCode()).isEqualTo("ORDER_REJECTED"));
        assertThat(state(a)).isEqualTo("REJECTED/RELEASE_SENT");
        assertThat(slots()).isZero();
        assertThat(wal.changes().stream().filter(c -> c.isOutbox() && "INSERT".equals(c.op()))).hasSize(1);

        Order b = waiting();
        assertThat(race(() -> cancel(b), () -> rejectOrder.reject(ref(b), "TOO_BUSY", owner)))
                .isInstanceOfSatisfying(StoreDecisionException.class, e -> assertThat(e.getCode()).isEqualTo("ORDER_NOT_REJECTABLE"));
        cancelledByCustomer(b, "RELEASE_SENT");
        assertThat(sent()).containsExactly("ReleaseStockReservation");
    }

    @Test
    @DisplayName("race with the deadline job: it passes over an order being cancelled; rejected first, the cancel is refused")
    void jobRace() throws Exception {
        Order a = waiting();
        jdbc.update("UPDATE orders SET accept_due_at = now() - interval '1 second'");
        tx.executeWithoutResult(s -> {
            cancel(a);
            try {
                assertThat(other.submit(deadlineJob::run).get(10, TimeUnit.SECONDS)).as("passes over the locked order")
                        .isEqualTo(RejectOverdueOrdersUseCase.RunResult.CLEAN);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        cancelledByCustomer(a, "RELEASE_SENT");
        assertThat(sent()).containsExactly("ReleaseStockReservation");

        Order b = waiting();
        jdbc.update("UPDATE orders SET accept_due_at = now() - interval '1 second' WHERE id = ?", b.id().getValue());
        assertThat(race(deadlineJob::run, () -> cancel(b)))
                .isInstanceOfSatisfying(CustomerCancelException.class, e -> assertThat(e.getCode()).isEqualTo("ORDER_REJECTED"));
        assertThat(state(b)).isEqualTo("REJECTED/RELEASE_SENT");
        assertThat(slots()).isZero();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @DisplayName("race with inventory's answer, either answer first or last: one Release, the slot back once")
    void replyRace(boolean confirmed) throws Exception {
        Order a = unanswered(Acceptance.manual());
        assertThat(race(() -> cancel(a), reply(confirmed ? Sagas.confirmed(a) : Sagas.confirmationFailed(a, "NOT_RESERVED"))))
                .isEqualTo("delivered");
        cancelledByCustomer(a, "RELEASE_SENT");
        assertThat(sent()).containsExactly("ReleaseStockReservation");

        Order b = unanswered(Acceptance.manual());
        Object answer = race(reply(confirmed ? Sagas.confirmed(b) : Sagas.confirmationFailed(b, "NOT_RESERVED")), () -> cancel(b));
        assertThat(answer).isInstanceOfSatisfying(CustomerOrderView.class,
                v -> assertThat(v.status()).isEqualTo(OrderStatus.CANCELLED));
        assertThat(state(b)).isEqualTo("CANCELLED/RELEASE_SENT");
        assertThat(((CustomerOrderView) answer).reason()).isEqualTo(confirmed ? "CUSTOMER_CANCELLED" : "STOCK_NOT_CONFIRMED");
        assertThat(slots()).isZero();
        assertThat(wal.changes().stream().filter(c -> c.isOutbox() && "INSERT".equals(c.op()))).hasSize(1);
    }

    @Test
    @DisplayName("race with inventory's answer for a store that accepts by itself, the answer first: accepted, the cancel is refused")
    void autoAcceptRace() throws Exception {
        Order o = unanswered(new Acceptance(true, 15, null, null, null, null, null));
        assertThat(race(reply(Sagas.confirmed(o)), () -> cancel(o)))
                .isInstanceOfSatisfying(CustomerCancelException.class, e -> assertThat(e.getCode()).isEqualTo("ORDER_ACCEPTED"));
        assertThat(state(o)).isEqualTo("ACCEPTED/CONFIRMED");
        assertThat(slots()).isEqualTo(1);
        assertThat(sent()).isEmpty();
    }

    @Test
    @DisplayName("two cancels at once: the second waits and gets the same answer; one Release, the slot back once")
    void doubleCancel() throws Exception {
        Order o = waiting();
        assertThat(race(() -> cancel(o), () -> cancel(o))).isInstanceOfSatisfying(CustomerOrderView.class,
                v -> assertThat(v.reason()).isEqualTo("CUSTOMER_CANCELLED"));
        cancelledByCustomer(o, "RELEASE_SENT");
        assertThat(sent()).containsExactly("ReleaseStockReservation");
    }
}
