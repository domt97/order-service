package com.dotran.oms.order.application.service.order;

import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.order.application.command.order.StoreOrderRef;
import com.dotran.oms.order.application.service.checkout.CheckoutTransactions;
import com.dotran.oms.order.application.usecase.order.AcceptOrderUseCase;
import com.dotran.oms.order.application.usecase.order.AdvanceOrderUseCase;
import com.dotran.oms.order.domain.enums.PreparationStep;
import com.dotran.oms.order.application.usecase.order.RejectOrderUseCase;
import com.dotran.oms.order.application.usecase.order.RejectOverdueOrdersUseCase;
import com.dotran.oms.order.application.usecase.order.RejectOverdueOrdersUseCase.RunResult;
import com.dotran.oms.order.domain.exception.StoreDecisionException;
import com.dotran.oms.order.domain.model.Order;
import com.dotran.oms.order.infrastructure.message.StockReplyConsumers;
import com.dotran.oms.order.support.PostgresIT;
import com.dotran.oms.order.support.Sagas;
import com.dotran.oms.order.support.WalSlot;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.RepeatedTest;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Store decisions racing each other and the deadline job, on real row locks: each order is decided exactly once, its
 * Release and slot give-back happen once, and nothing deadlocks.
 */
class StoreOrderConcurrencyIT extends PostgresIT {

    @Autowired
    private StockReplyConsumers consumers;
    @Autowired
    private CheckoutTransactions transactions;
    @Autowired
    private RejectOverdueOrdersUseCase job;
    @Autowired
    private AcceptOrderUseCase acceptOrder;
    @Autowired
    private RejectOrderUseCase rejectOrder;
    @Autowired
    private AdvanceOrderUseCase advanceOrder;
    @Autowired
    private MeterRegistry registry;

    private WalSlot wal;
    private final UUID customer = UUID.randomUUID();
    private final UUID merchant = UUID.randomUUID();

    @BeforeEach
    void slot() {
        wal = WalSlot.create(jdbc, "order_store_concurrency_it");
    }

    @AfterEach
    void dropSlot() {
        wal.drop();
    }

    private Order confirmed(UUID store) throws Exception {
        Order o = Sagas.place(transactions, customer, merchant, store).order(store);
        Sagas.deliver(consumers, Sagas.reserved(o));
        Sagas.deliver(consumers, Sagas.confirmed(o));
        return o;
    }

    private StoreOrderRef ref(Order o) {
        return new StoreOrderRef(o.merchantId(), o.storeId(), o.id());
    }

    /** Runs the tasks at the same moment; returns each one's result or thrown exception. */
    private List<Object> together(List<Callable<Object>> tasks) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
        try {
            List<Future<Object>> futures = new ArrayList<>();
            for (Callable<Object> task : tasks) {
                futures.add(pool.submit(() -> {
                    start.await();
                    try {
                        return task.call();
                    } catch (RuntimeException e) {
                        return e;
                    }
                }));
            }
            start.countDown();
            List<Object> results = new ArrayList<>();
            for (Future<Object> f : futures) {
                results.add(f.get(30, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    private long releases() {
        return wal.changes().stream().filter(c -> c.isOutbox() && "INSERT".equals(c.op())
                && c.data().contains("'ReleaseStockReservation'")).count();
    }

    private int decisions(Order o) {
        return count("SELECT count(*) FROM order_transitions WHERE order_id = ? AND from_status = 'PLACED' AND "
                + "to_status IN ('ACCEPTED', 'REJECTED')", o.id().getValue());
    }

    private double missed() {
        var c = registry.find("order.saga.counter.giveback.missed").counter();
        return c == null ? 0 : c.count();
    }

    @RepeatedTest(5)
    @DisplayName("staff accept vs the job at the deadline: exactly one wins; accepted → no Release, rejected → one Release and a 409 for the accept")
    void acceptVsJob() throws Exception {
        UUID store = UUID.randomUUID();
        Order o = confirmed(store);
        jdbc.update("UPDATE orders SET accept_due_at = now() + INTERVAL '30 milliseconds' WHERE id = ?",
                o.id().getValue());
        wal.changes();
        Thread.sleep(25);
        List<Object> results = together(List.of(() -> acceptOrder.accept(ref(o), ownerOf(ref(o))), () -> {
            Thread.sleep(5);
            return job.run();
        }));
        // If the job ran just before the deadline and the accept just after it, neither decided: the next run does.
        Thread.sleep(50);
        assertThat(job.run()).isEqualTo(RunResult.CLEAN);

        String status = jdbc.queryForObject("SELECT status FROM orders WHERE id = ?", String.class, o.id().getValue());
        assertThat(decisions(o)).isEqualTo(1);
        if (status.equals("ACCEPTED")) {
            assertThat(releases()).isZero();
            assertThat(count("SELECT placed_count FROM store_day_counters WHERE store_id = ?", store)).isEqualTo(1);
        } else {
            assertThat(status).isEqualTo("REJECTED");
            assertThat(results.get(0)).isInstanceOfSatisfying(StoreDecisionException.class,
                    e -> assertThat(e.getCode()).isEqualTo("ACCEPT_WINDOW_CLOSED"));
            assertThat(releases()).isEqualTo(1);
            assertThat(count("SELECT placed_count FROM store_day_counters WHERE store_id = ?", store)).isZero();
        }
        assertThat(results.get(1)).isEqualTo(RunResult.CLEAN);
    }

    @RepeatedTest(5)
    @DisplayName("staff reject vs the job on two overdue orders of one store: each rejected once, two Releases, the slot back twice, no deadlock")
    void rejectVsJob() throws Exception {
        UUID store = UUID.randomUUID();
        Order first = confirmed(store);
        Order second = confirmed(store);
        jdbc.update("UPDATE orders SET accept_due_at = now() - INTERVAL '1 second' WHERE store_id = ?", store);
        wal.changes();
        double missedBefore = missed();

        List<Object> results = together(List.of(() -> rejectOrder.reject(ref(first), "TOO_BUSY", ownerOf(ref(first))), job::run));

        assertThat(results.get(1)).isEqualTo(RunResult.CLEAN);
        assertThat(decisions(first)).isEqualTo(1);
        assertThat(decisions(second)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM orders WHERE store_id = ? AND status = 'REJECTED'", store)).isEqualTo(2);
        assertThat(releases()).isEqualTo(2);
        assertThat(count("SELECT placed_count FROM store_day_counters WHERE store_id = ?", store)).isZero();
        assertThat(missed()).isEqualTo(missedBefore);
        String firstReason = jdbc.queryForObject("SELECT reject_reason FROM orders WHERE id = ?", String.class,
                first.id().getValue());
        assertThat(firstReason).isIn("TOO_BUSY", "ACCEPT_TIMEOUT");
    }

    @RepeatedTest(5)
    @DisplayName("staff reject of A while a sibling's ConfirmationFailed cancels B (checkout lock vs order lock): both done, each slot back once, no deadlock")
    void rejectVsSiblingReply() throws Exception {
        UUID storeA = UUID.randomUUID();
        UUID storeB = UUID.randomUUID();
        var placed = Sagas.place(transactions, customer, merchant, storeA, storeB);
        Order a = placed.order(storeA);
        Order b = placed.order(storeB);
        Sagas.deliver(consumers, Sagas.reserved(a));
        Sagas.deliver(consumers, Sagas.reserved(b));
        Sagas.deliver(consumers, Sagas.confirmed(a));
        wal.changes();
        double missedBefore = missed();

        List<Object> results = together(List.of(() -> rejectOrder.reject(ref(a), "TOO_BUSY", ownerOf(ref(a))), () -> {
            Sagas.deliver(consumers, Sagas.confirmationFailed(b, "ORDER_CLOSED"));
            return null;
        }));

        assertThat(results).noneMatch(r -> r instanceof Throwable);
        assertThat(jdbc.queryForObject("SELECT status || '/' || stock_state FROM orders WHERE id = ?", String.class,
                a.id().getValue())).isEqualTo("REJECTED/RELEASE_SENT");
        assertThat(jdbc.queryForObject("SELECT status || '/' || stock_state FROM orders WHERE id = ?", String.class,
                b.id().getValue())).isEqualTo("CANCELLED/RELEASE_SENT");
        assertThat(releases()).isEqualTo(2);
        assertThat(count("SELECT placed_count FROM store_day_counters WHERE store_id = ?", storeA)).isZero();
        assertThat(count("SELECT placed_count FROM store_day_counters WHERE store_id = ?", storeB)).isZero();
        assertThat(missed()).isEqualTo(missedBefore);
    }

    @RepeatedTest(5)
    @DisplayName("two job instances at once on 10 overdue orders over 2 stores: each rejected once, 10 Releases, every slot back once")
    void twoJobs() throws Exception {
        UUID storeA = UUID.randomUUID();
        UUID storeB = UUID.randomUUID();
        List<Order> all = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            all.add(confirmed(storeA));
            all.add(confirmed(storeB));
        }
        jdbc.update("UPDATE orders SET accept_due_at = now() - INTERVAL '1 second' WHERE store_id IN (?, ?)", storeA,
                storeB);
        wal.changes();
        double missedBefore = missed();

        List<Object> results = together(List.of(job::run, job::run));

        assertThat(results).containsOnly(RunResult.CLEAN);
        for (Order o : all) {
            assertThat(decisions(o)).isEqualTo(1);
        }
        assertThat(releases()).isEqualTo(10);
        assertThat(count("SELECT sum(placed_count) FROM store_day_counters WHERE store_id IN (?, ?)", storeA, storeB))
                .isZero();
        assertThat(missed()).isEqualTo(missedBefore);
    }

    @RepeatedTest(5)
    @DisplayName("two staff members accept one order at once: one ACCEPTED history row naming one of them; the other is a repeat and writes nothing")
    void twoStaffAccept() throws Exception {
        UUID store = UUID.randomUUID();
        Order o = confirmed(store);
        grantAccess("kc-hoa", merchant, "STAFF", false, true, store);
        grantAccess("kc-an", merchant, "MANAGER", false, true, store);
        List<Object> results = together(List.of(() -> acceptOrder.accept(ref(o), UserId.of("kc-hoa")),
                () -> acceptOrder.accept(ref(o), UserId.of("kc-an"))));
        assertThat(results).allSatisfy(r -> assertThat(r).isNotInstanceOf(Throwable.class));
        List<String> actors = jdbc.queryForList("SELECT actor_user_id FROM order_transitions WHERE order_id = ? "
                + "AND to_status = 'ACCEPTED'", String.class, o.id().getValue());
        assertThat(actors).singleElement().isIn("kc-hoa", "kc-an");
    }

    @RepeatedTest(5)
    @DisplayName("preparing and ready clicked at once, ready twice: READY once, never back to PREPARING; nobody gets an error")
    void prepareVsReady() throws Exception {
        UUID store = UUID.randomUUID();
        Order o = confirmed(store);
        acceptOrder.accept(ref(o), ownerOf(ref(o)));
        List<Object> results = together(List.of(
                () -> advanceOrder.advance(ref(o), PreparationStep.PREPARING, ownerOf(ref(o))),
                () -> advanceOrder.advance(ref(o), PreparationStep.READY, ownerOf(ref(o))),
                () -> advanceOrder.advance(ref(o), PreparationStep.READY, ownerOf(ref(o)))));
        assertThat(results).allSatisfy(r -> assertThat(r).isNotInstanceOf(Throwable.class));
        assertThat(jdbc.queryForObject("SELECT status FROM orders WHERE id = ?", String.class, o.id().getValue()))
                .isEqualTo("READY");
        assertThat(count("SELECT count(*) FROM order_transitions WHERE order_id = ? AND to_status = 'READY'",
                o.id().getValue())).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM order_transitions WHERE order_id = ? AND from_status = 'READY'",
                o.id().getValue())).isZero();
    }
}
