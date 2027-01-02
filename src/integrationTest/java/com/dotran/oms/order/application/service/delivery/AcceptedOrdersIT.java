package com.dotran.oms.order.application.service.delivery;

import com.dotran.oms.order.application.command.order.StoreOrderRef;
import com.dotran.oms.order.application.service.checkout.CheckoutTransactions;
import com.dotran.oms.order.application.usecase.delivery.BookDeliveriesUseCase;
import com.dotran.oms.order.application.usecase.order.AcceptOrderUseCase;
import com.dotran.oms.order.domain.model.Order;
import com.dotran.oms.order.domain.valueobject.Acceptance;
import com.dotran.oms.order.infrastructure.message.StockReplyConsumers;
import com.dotran.oms.order.support.PostgresIT;
import com.dotran.oms.order.support.Sagas;
import org.junit.jupiter.api.AfterEach;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/** Base of the delivery ITs: orders that went through placement and stock, and their {@code deliveries} row. */
abstract class AcceptedOrdersIT extends PostgresIT {

    @Autowired
    protected StockReplyConsumers consumers;
    @Autowired
    protected CheckoutTransactions checkouts;
    @Autowired
    protected AcceptOrderUseCase acceptOrder;
    @Autowired
    protected BookDeliveriesUseCase job;

    protected final ExecutorService other = Executors.newFixedThreadPool(2);
    protected final UUID merchant = UUID.randomUUID();
    protected final UUID store = UUID.randomUUID();

    @AfterEach
    void stopThreads() {
        other.shutdownNow();
    }

    /** Waits for its store; 32,000 of items and 25,000 of delivery. */
    protected Order waiting() throws Exception {
        return confirmed(Acceptance.manual());
    }

    protected Order confirmed(Acceptance acceptance) throws Exception {
        Order o = Sagas.place(checkouts, UUID.randomUUID(), merchant, s -> acceptance, store).order(store);
        Sagas.deliver(consumers, Sagas.reserved(o));
        Sagas.deliver(consumers, Sagas.confirmed(o));
        return o;
    }

    protected Order accepted() throws Exception {
        Order o = waiting();
        acceptOrder.accept(ref(o), ownerOf(ref(o)));
        return o;
    }

    /** Accepted and booked. */
    protected Order booked() throws Exception {
        Order o = accepted();
        job.run();
        assertThat(row(o)).containsEntry("state", "BOOKED");
        return o;
    }

    protected static StoreOrderRef ref(Order o) {
        return new StoreOrderRef(o.merchantId(), o.storeId(), o.id());
    }

    protected Map<String, Object> row(Order o) {
        return jdbc.queryForMap("SELECT * FROM deliveries WHERE order_id = ?", o.id().getValue());
    }

    protected Map<String, Object> order(Order o) {
        return jdbc.queryForMap("SELECT * FROM orders WHERE id = ?", o.id().getValue());
    }

    protected String state(Order o) {
        return order(o).get("status") + "/" + order(o).get("stock_state");
    }

    protected void due(Order o) {
        jdbc.update("UPDATE deliveries SET next_at = now() - interval '1 second' WHERE order_id = ?", o.id().getValue());
    }

    /**
     * {@code first} runs in an open transaction, {@code second} starts and must wait for a lock of it; then {@code first}
     * commits. Returns what {@code second} answered or threw.
     */
    protected Object race(Callable<?> first, Callable<?> second) throws Exception {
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
}
