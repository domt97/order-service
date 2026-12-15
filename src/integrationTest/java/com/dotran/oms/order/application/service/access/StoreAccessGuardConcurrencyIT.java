package com.dotran.oms.order.application.service.access;

import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.exception.NotFoundException;
import com.dotran.oms.order.application.command.order.StoreOrderRef;
import com.dotran.oms.order.application.service.checkout.CheckoutTransactions;
import com.dotran.oms.order.application.usecase.order.AcceptOrderUseCase;
import com.dotran.oms.order.domain.model.Order;
import com.dotran.oms.order.infrastructure.message.StockReplyConsumers;
import com.dotran.oms.order.support.PostgresIT;
import com.dotran.oms.order.support.Sagas;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The guard reads {@code store_access} without a row lock: while the consumer's transaction holds a member's row (here an
 * uncommitted REMOVED snapshot, as the upsert leaves it), a staff accept neither waits nor sees the uncommitted change;
 * once it commits, the member is refused (revocation is eventual, U5) and nothing is written.
 */
@DisplayName("Store access guard vs the projection's writer")
class StoreAccessGuardConcurrencyIT extends PostgresIT {

    @Autowired private CheckoutTransactions transactions;
    @Autowired private StockReplyConsumers consumers;
    @Autowired private AcceptOrderUseCase acceptOrder;

    private final UUID merchant = UUID.randomUUID();
    private final UUID store = UUID.randomUUID();

    private Order confirmed() throws Exception {
        Order o = Sagas.place(transactions, UUID.randomUUID(), merchant, store).order(store);
        Sagas.deliver(consumers, Sagas.reserved(o));
        Sagas.deliver(consumers, Sagas.confirmed(o));
        return o;
    }

    private static StoreOrderRef ref(Order o) {
        return new StoreOrderRef(o.merchantId(), o.storeId(), o.id());
    }

    @Test
    @DisplayName("a held store_access row: the accept returns at once (old committed row); after the REMOVED commit: 404, nothing written")
    void noLockAndRevocation() throws Exception {
        Order first = confirmed();
        Order second = confirmed();
        UserId hoa = UserId.of("kc-hoa");
        grantAccess(hoa.getValue(), merchant, "STAFF", false, true, store);

        ExecutorService pool = Executors.newSingleThreadExecutor();
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            Future<?> writer = pool.submit(() -> tx.executeWithoutResult(s -> {
                jdbc.update("UPDATE store_access SET active = false, store_ids = '{}', version = version + 1, "
                        + "updated_at = now() WHERE user_id = ? AND merchant_id = ?", hoa.getValue(), merchant);
                held.countDown();
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }));
            assertThat(held.await(5, TimeUnit.SECONDS)).isTrue();

            long started = System.nanoTime();
            acceptOrder.accept(ref(first), hoa);
            long tookMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
            assertThat(tookMs).as("the guard must not wait on the held row (lock timeout is 2 s)").isLessThan(1_000);
            assertThat(count("SELECT count(*) FROM pg_locks WHERE NOT granted")).isZero();

            release.countDown();
            writer.get(5, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
        assertThat(jdbc.queryForObject("SELECT status FROM orders WHERE id = ?", String.class, first.id().getValue()))
                .isEqualTo("ACCEPTED");

        int history = count("SELECT count(*) FROM order_transitions");
        assertThatThrownBy(() -> acceptOrder.accept(ref(second), hoa)).isInstanceOf(NotFoundException.class)
                .hasMessage("Order not found");
        assertThat(count("SELECT count(*) FROM order_transitions")).isEqualTo(history);
        assertThat(jdbc.queryForObject("SELECT status FROM orders WHERE id = ?", String.class, second.id().getValue()))
                .isEqualTo("PLACED");
    }
}
