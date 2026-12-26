package com.dotran.oms.order.infrastructure.config;

import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.order.application.repository.CheckoutRepository;
import com.dotran.oms.order.application.repository.TransactionTimeoutRepository;
import com.dotran.oms.order.application.service.checkout.CheckoutTransactions;
import com.dotran.oms.order.application.service.stock.ReserveTimeoutService;
import com.dotran.oms.order.application.service.stock.StockCommandResendService;
import com.dotran.oms.order.application.usecase.stock.ExpireDueReservesUseCase.RunResult;
import com.dotran.oms.order.common.id.CartId;
import com.dotran.oms.order.infrastructure.message.PlaceCheckoutConsumer;
import com.dotran.oms.order.support.PostgresIT;
import com.dotran.oms.order.support.Sagas;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.kafka.listener.ListenerExecutionFailedException;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.util.AopTestUtils;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

/**
 * A database that stops answering in the middle of a transaction (the container is frozen): the pool's
 * {@code socketTimeout} ends the statement or the commit, a listener's record is retried without limit and never
 * dead-lettered, and a job's run stops. As inventory-service's test of the same name.
 */
@TestPropertySource(properties = "spring.datasource.hikari.data-source-properties.socketTimeout=2")
@DisplayName("A connection that dies in a transaction (Postgres)")
class BrokenConnectionIT extends PostgresIT {

    private static final UUID CUSTOMER = UUID.randomUUID();
    private static final UUID MERCHANT = UUID.randomUUID();
    private static final UUID STORE = UUID.randomUUID();

    @SpyBean private TransactionTimeoutRepository timeouts;
    @Autowired private CheckoutRepository checkouts;
    @Autowired private CheckoutTransactions transactions;
    @Autowired private PlaceCheckoutConsumer consumer;
    @Autowired private ReserveTimeoutService reserveTimeout;
    @Autowired private StockCommandResendService resend;

    private void assertConnectionFailure(Throwable failure) {
        assertThat(failure).isNotNull();
        assertThat(KafkaErrorHandlingConfig.isConnectionFailure(
                new ListenerExecutionFailedException("listener failed", failure))).as("%s", failure).isTrue();
        // The pool replaces the dead connection.
        assertThat(count("SELECT 1")).isEqualTo(1);
    }

    /** Runs {@code statement} on a connection whose server stops answering after the transaction has started. */
    private Throwable failureOf(Runnable statement) {
        long start = System.nanoTime();
        Throwable failure = catchThrowable(() -> tx.executeWithoutResult(s -> {
            count("SELECT 1");
            freeze();
            try {
                statement.run();
            } finally {
                unfreeze();
            }
        }));
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(10));
        return failure;
    }

    /**
     * The {@code nth} transaction of the service under test loses its server: right after its first statement, or at the
     * commit. Only that one; the test must {@link #unfreeze} afterwards.
     */
    private void freezeTransaction(int nth, boolean atCommit) {
        AtomicInteger started = new AtomicInteger();
        TransactionTimeoutRepository spy = AopTestUtils.getUltimateTargetObject(timeouts);
        doAnswer(call -> {
            call.callRealMethod();
            if (started.incrementAndGet() == nth) {
                if (atCommit) {
                    TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                        @Override
                        public void beforeCommit(boolean readOnly) {
                            freeze();
                        }
                    });
                } else {
                    freeze();
                }
            }
            return null;
        }).when(spy).applyLocal(any(), any());
    }

    @Test
    @DisplayName("applyLocal, the first statement of every transaction")
    void applyLocal() {
        assertConnectionFailure(failureOf(() -> timeouts.applyLocal(Duration.ofSeconds(2), Duration.ofSeconds(3))));
    }

    @Test
    @DisplayName("a repository query")
    void repository() {
        assertConnectionFailure(failureOf(() -> checkouts.findByKey(CartId.of(UUID.randomUUID()), 1,
                CustomerId.of(CUSTOMER))));
    }

    @Test
    @DisplayName("PlaceCheckout, the server gone at the commit: a connection failure; the repeated record leaves one checkout")
    void placeCheckoutAtCommit() throws Exception {
        UUID cart = UUID.randomUUID();
        ConsumerRecord<String, String> record = new ConsumerRecord<>("PlaceCheckout", 0, 0L, cart.toString(),
                placeCheckout(cart));
        freezeTransaction(1, true);

        Throwable failure;
        try {
            failure = catchThrowable(() -> consumer.consume(record));
        } finally {
            unfreeze();
        }
        assertConnectionFailure(failure);

        // Whether the lost commit was applied is not known; the retry works either way.
        consumer.consume(record);
        assertThat(count("SELECT count(*) FROM checkouts WHERE cart_id = ?", cart)).isEqualTo(1);
    }

    @Test
    @DisplayName("reserve timeout: the run stops, and the checkout is neither expired nor deferred")
    void reserveTimeoutJob() {
        UUID checkout = Sagas.place(transactions, CUSTOMER, MERCHANT, STORE).checkout().id().getValue();
        jdbc.update("UPDATE checkouts SET reserve_due_at = now() - interval '1 second' WHERE id = ?", checkout);
        String row = "SELECT status || reserve_due_at FROM checkouts WHERE id = ?";
        String before = jdbc.queryForObject(row, String.class, checkout);
        // The first transaction reads the gauge, the second one takes the checkout.
        freezeTransaction(2, false);

        RunResult result;
        try {
            result = reserveTimeout.run();
        } finally {
            unfreeze();
        }

        assertThat(result).isEqualTo(RunResult.ABORTED);
        assertThat(jdbc.queryForObject(row, String.class, checkout)).isEqualTo(before);
    }

    @Test
    @DisplayName("stock command re-send: the run stops, and the order is neither re-sent nor deferred")
    void resendJob() {
        UUID order = Sagas.place(transactions, CUSTOMER, MERCHANT, STORE).order(STORE).id().getValue();
        jdbc.update("UPDATE orders SET stock_state = 'RELEASE_SENT', stock_due_at = now() - interval '1 second' "
                + "WHERE id = ?", order);
        String row = "SELECT stock_state || stock_attempts || stock_due_at FROM orders WHERE id = ?";
        String before = jdbc.queryForObject(row, String.class, order);
        freezeTransaction(1, false);

        RunResult result;
        try {
            result = resend.run();
        } finally {
            unfreeze();
        }

        assertThat(result).isEqualTo(RunResult.ABORTED);
        assertThat(jdbc.queryForObject(row, String.class, order)).isEqualTo(before);
    }

    private static String placeCheckout(UUID cart) {
        return """
                {"eventId":"%s","eventType":"PlaceCheckout","occurredAt":"%s","customerId":"%s","cartId":"%s",
                 "cartVersion":3,"requestedAt":"%s",
                 "delivery":{"address":{"line1":"1 Le Loi","city":"Ho Chi Minh","country":"VN"},
                             "recipientName":"Nguyen Van A","phone":"0901234567"},
                 "stores":[{"merchantId":"%s","storeId":"%s","quoteId":"%s",
                            "lines":[{"lineId":"%s","productId":"%s","sku":"TS-M","quantity":1}]}]}
                """.formatted(UUID.randomUUID(), Instant.now(), CUSTOMER, cart, Instant.now(), MERCHANT, STORE,
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
    }
}
