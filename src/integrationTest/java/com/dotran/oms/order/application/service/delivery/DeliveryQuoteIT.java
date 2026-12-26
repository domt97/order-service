package com.dotran.oms.order.application.service.delivery;

import java.util.Set;
import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.order.application.command.checkout.PlaceCheckoutCmd;
import com.dotran.oms.order.application.command.delivery.QuoteDeliveryCmd;
import com.dotran.oms.order.application.command.order.StoreOrderRef;
import com.dotran.oms.order.application.dto.delivery.StoreDeliveryQuote;
import com.dotran.oms.order.application.repository.DeliveryQuoteRepository;
import com.dotran.oms.order.application.support.DbFailures;
import com.dotran.oms.order.application.service.checkout.CheckoutTransactions;
import com.dotran.oms.order.application.service.delivery.DeliveryQuoteTransactions.ShownFee;
import com.dotran.oms.order.application.usecase.delivery.PurgeDeliveryQuotesUseCase;
import com.dotran.oms.order.application.usecase.delivery.QuoteDeliveryUseCase;
import com.dotran.oms.order.application.usecase.order.AcceptOrderUseCase;
import com.dotran.oms.order.domain.valueobject.DeliveryFee;
import com.dotran.oms.order.infrastructure.message.StockReplyConsumers;
import com.dotran.oms.order.support.PostgresIT;
import com.dotran.oms.order.support.Sagas;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Delivery quotes on Postgres")
class DeliveryQuoteIT extends PostgresIT {

    private static final PlaceCheckoutCmd.Address ADDRESS =
            new PlaceCheckoutCmd.Address("1 Le Loi", null, null, null, "HCM", "VN", null);

    @Autowired private DeliveryQuoteRepository quoteRepository;
    @Autowired private DeliveryQuoteTransactions transactions;
    @Autowired private QuoteDeliveryUseCase quoteDelivery;
    @Autowired private PurgeDeliveryQuotesUseCase purge;
    @Autowired private CheckoutTransactions checkoutTransactions;
    @Autowired private StockReplyConsumers stockReplies;
    @Autowired private AcceptOrderUseCase acceptOrder;

    private final UUID customer = UUID.randomUUID();
    private final UUID merchant = UUID.randomUUID();
    private final UUID store = UUID.randomUUID();
    private final Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);

    private static DeliveryFee vnd(String amount) {
        return new DeliveryFee(new BigDecimal(amount), "VND");
    }

    private UUID shown(UUID customer, UUID merchant, DeliveryFee fee, Instant at) {
        return inTx(() -> quoteRepository.shown(CustomerId.of(customer), MerchantId.of(merchant), StoreId.of(store), fee, at));
    }

    private Instant quotedAt(UUID id) {
        return jdbc.queryForObject("SELECT quoted_at FROM delivery_quotes WHERE id = ?", java.sql.Timestamp.class, id).toInstant();
    }

    @Test
    @DisplayName("the same fee keeps its id and gets the newer time, never an older one")
    void sameFee() {
        UUID id = shown(customer, merchant, vnd("25000"), now);
        assertThat(shown(customer, merchant, vnd("25000.0"), now.plusSeconds(60))).isEqualTo(id);
        assertThat(quotedAt(id)).isEqualTo(now.plusSeconds(60));
        assertThat(shown(customer, merchant, vnd("25000"), now.minusSeconds(60))).isEqualTo(id);
        assertThat(quotedAt(id)).isEqualTo(now.plusSeconds(60));
        assertThat(count("SELECT count(*) FROM delivery_quotes")).isEqualTo(1);
    }

    @Test
    @DisplayName("another fee, currency or customer: a row of its own; another merchant for the store: refused, nothing changed")
    void otherRows() {
        UUID id = shown(customer, merchant, vnd("25000"), now);
        assertThat(List.of(shown(customer, merchant, vnd("30000"), now),
                shown(customer, merchant, new DeliveryFee(new BigDecimal("25000"), "USD"), now),
                shown(UUID.randomUUID(), merchant, vnd("25000"), now))).doesNotHaveDuplicates().doesNotContain(id);
        assertThatThrownBy(() -> shown(customer, UUID.randomUUID(), vnd("25000"), now.plusSeconds(1)))
                .isInstanceOf(IllegalStateException.class);
        assertThat(quotedAt(id)).isEqualTo(now);
        assertThat(count("SELECT count(*) FROM delivery_quotes")).isEqualTo(4);
    }

    @Test
    @DisplayName("two requests of one customer with the stores in opposite order: no deadlock, the same quotes")
    void oppositeOrder() throws Exception {
        List<ShownFee> stores = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            stores.add(new ShownFee(merchant, UUID.randomUUID(), vnd("25000")));
        }
        List<ShownFee> reversed = new ArrayList<>(stores);
        java.util.Collections.reverse(reversed);
        CyclicBarrier together = new CyclicBarrier(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < 30; round++) {
                List<Future<java.util.Map<UUID, UUID>>> ids = new ArrayList<>();
                for (List<ShownFee> request : List.of(stores, reversed)) {
                    ids.add(pool.submit(() -> {
                        together.await(10, TimeUnit.SECONDS);
                        return transactions.store(CustomerId.of(customer), request, now);
                    }));
                }
                assertThat(ids.get(0).get(20, TimeUnit.SECONDS)).hasSize(10).isEqualTo(ids.get(1).get(20, TimeUnit.SECONDS));
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("the use case end to end: a row with this customer, merchant and store; asked again, the same quote")
    void endToEnd() {
        QuoteDeliveryCmd cmd = new QuoteDeliveryCmd(CustomerId.of(customer), ADDRESS,
                List.of(new QuoteDeliveryCmd.Store(merchant, store)));
        List<StoreDeliveryQuote> first = quoteDelivery.quote(cmd);
        assertThat(first).singleElement().satisfies(q -> assertThat(q.fee()).isEqualTo(vnd("25000")));
        assertThat(quoteDelivery.quote(cmd)).isEqualTo(first);
        assertThat(count("SELECT count(*) FROM delivery_quotes WHERE id = ? AND customer_id = ? AND merchant_id = ? "
                + "AND store_id = ? AND fee = 25000 AND currency = 'VND'", first.get(0).quoteId(), customer, merchant, store))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("purge: older than the limit goes, exactly on it stays; in batches, oldest first")
    void purgeBoundary() {
        UUID edge = shown(customer, merchant, vnd("1"), now);
        UUID older = shown(customer, merchant, vnd("2"), now.minus(1, ChronoUnit.MICROS));
        shown(customer, merchant, vnd("3"), now.minusSeconds(2));
        shown(customer, merchant, vnd("4"), now.minusSeconds(3));
        assertThat(transactions.purge(now, 2)).isEqualTo(2);
        assertThat(jdbc.queryForList("SELECT id FROM delivery_quotes", UUID.class)).containsExactlyInAnyOrder(edge, older);
        assertThat(transactions.purge(now, 2)).isEqualTo(1);
        assertThat(transactions.purge(now, 2)).isZero();
        assertThat(jdbc.queryForList("SELECT id FROM delivery_quotes", UUID.class)).containsExactly(edge);
    }

    @Test
    @DisplayName("the job's run with the committed settings: 24 h old stays, 26 h old goes")
    void purgeRun() {
        UUID valid = shown(customer, merchant, vnd("1"), now.minus(Duration.ofHours(24)));
        shown(customer, merchant, vnd("2"), now.minus(Duration.ofHours(26)));
        assertThat(purge.run()).isEqualTo(1);
        assertThat(jdbc.queryForList("SELECT id FROM delivery_quotes", UUID.class)).containsExactly(valid);
    }

    @Test
    @DisplayName("a quote being shown again is not purged: the purge skips it, and the quote keeps its id")
    void refreshFirst() throws Exception {
        UUID id = shown(customer, merchant, vnd("25000"), now.minus(Duration.ofHours(30)));
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            UUID refreshed = inTx(() -> {
                UUID same = quoteRepository.shown(CustomerId.of(customer), MerchantId.of(merchant), StoreId.of(store),
                        vnd("25000"), now);
                try {
                    assertThat(pool.submit(() -> transactions.purge(now.minusSeconds(60), 10)).get(10, TimeUnit.SECONDS)).isZero();
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
                return same;
            });
            assertThat(refreshed).isEqualTo(id);
            assertThat(quotedAt(id)).isEqualTo(now);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("a quote shown again while the purge deletes it: waits, then a new row, so the id given out exists")
    void purgeFirst() throws Exception {
        UUID old = shown(customer, merchant, vnd("25000"), now.minus(Duration.ofHours(30)));
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<UUID> refresh = inTx(() -> {
                assertThat(quoteRepository.deleteShownBefore(now.minusSeconds(60), 10)).isEqualTo(1);
                Future<UUID> waiting = pool.submit(() -> transactions.store(CustomerId.of(customer),
                        List.of(new ShownFee(merchant, store, vnd("25000"))), now).get(store));
                assertThatThrownBy(() -> waiting.get(500, TimeUnit.MILLISECONDS))
                        .isInstanceOf(java.util.concurrent.TimeoutException.class);
                return waiting;
            });
            UUID id = refresh.get(10, TimeUnit.SECONDS);
            assertThat(id).isNotEqualTo(old);
            assertThat(quotedAt(id)).isEqualTo(now);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("a quote row locked by someone else: the write gives up after 2 s (55P03), so a request never hangs on it")
    void lockedRow() throws Exception {
        shown(customer, merchant, vnd("25000"), now);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            inTx(() -> {
                jdbc.queryForList("SELECT id FROM delivery_quotes FOR UPDATE");
                long start = System.nanoTime();
                assertThatThrownBy(() -> pool.submit(() -> transactions.store(CustomerId.of(customer),
                        List.of(new ShownFee(merchant, store, vnd("25000"))), now)).get(10, TimeUnit.SECONDS))
                        .satisfies(e -> assertThat(DbFailures.describe(e.getCause())).contains("55P03"));
                assertThat(Duration.ofNanos(System.nanoTime() - start)).isBetween(Duration.ofMillis(1800), Duration.ofSeconds(8));
                return null;
            });
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("10 requests stuck at stores-service: the 11th is refused, and a store still accepts its order")
    void storesKeepWorking() throws Exception {
        Sagas.Placed placed = Sagas.place(checkoutTransactions, customer, merchant, store);
        var order = placed.orders().get(0);
        Sagas.deliver(stockReplies, Sagas.reserved(order));
        Sagas.deliver(stockReplies, Sagas.confirmed(order));
        StoreOrderRef ref = new StoreOrderRef(order.merchantId(), order.storeId(), order.id());

        CountDownLatch asking = new CountDownLatch(1);
        CountDownLatch answer = new CountDownLatch(1);
        quotes = new StubQuotes(s -> {
            asking.countDown();
            try {
                answer.await(20, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return StubQuotes.open();
        });
        QuoteDeliveryCmd cmd = new QuoteDeliveryCmd(CustomerId.of(customer), ADDRESS,
                List.of(new QuoteDeliveryCmd.Store(merchant, store)));
        ExecutorService pool = Executors.newFixedThreadPool(10);
        try {
            List<Future<?>> requests = new ArrayList<>();
            for (int i = 0; i < 10; i++) {
                requests.add(pool.submit(() -> quoteDelivery.quote(cmd)));
            }
            assertThat(asking.await(10, TimeUnit.SECONDS)).isTrue();
            // The other nine wait for their turn; once all ten are in, one more is refused.
            org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(Duration.ofSeconds(3), () -> {
                while (((java.util.concurrent.ThreadPoolExecutor) pool).getActiveCount() < 10) {
                    Thread.sleep(10);
                }
                Thread.sleep(200);
            });
            assertThatThrownBy(() -> quoteDelivery.quote(cmd)).isInstanceOf(DeliveryQuotesBusyException.class);
            assertThat(acceptOrder.accept(ref, ownerOf(ref)).status().name()).isEqualTo("ACCEPTED");
            answer.countDown();
            for (Future<?> request : requests) {
                request.get(20, TimeUnit.SECONDS);
            }
        } finally {
            answer.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("findShown: only this customer's quotes among the ids, with fee and time; no ids → none")
    void findShown() {
        UUID mine = shown(customer, merchant, vnd("25000"), now);
        shown(customer, merchant, vnd("30000"), now);
        UUID theirs = shown(UUID.randomUUID(), merchant, vnd("25000"), now);
        assertThat(inTx(() -> quoteRepository.findShown(CustomerId.of(customer), Set.of(mine, theirs, UUID.randomUUID()))))
                .containsExactly(new DeliveryQuoteRepository.ShownQuote(mine, merchant, store, vnd("25000"), now));
        assertThat(inTx(() -> quoteRepository.findShown(CustomerId.of(customer), Set.of()))).isEmpty();
    }
}
