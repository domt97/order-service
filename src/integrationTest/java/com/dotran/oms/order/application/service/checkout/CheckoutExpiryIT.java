package com.dotran.oms.order.application.service.checkout;

import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.core.exception.NotFoundException;
import com.dotran.oms.order.application.command.checkout.ExpireCheckoutCmd;
import com.dotran.oms.order.application.command.checkout.PlaceCheckoutCmd;
import com.dotran.oms.order.application.dto.checkout.CheckoutOutcome;
import com.dotran.oms.order.application.dto.quote.OrderQuote;
import com.dotran.oms.order.application.dto.quote.QuoteResult;
import com.dotran.oms.order.application.metrics.SagaMetrics.FailureKind;
import com.dotran.oms.order.application.repository.CheckoutRepository;
import com.dotran.oms.order.application.support.DbFailures;
import com.dotran.oms.order.application.usecase.checkout.ExpireCheckoutUseCase;
import com.dotran.oms.order.application.usecase.checkout.PlaceCheckoutUseCase;
import com.dotran.oms.order.application.usecase.checkout.PlaceCheckoutUseCase.PlaceCheckoutOutcome;
import com.dotran.oms.order.common.id.CartId;
import com.dotran.oms.core.domain.id.EventId;
import com.dotran.oms.order.domain.enums.CheckoutStatus;
import com.dotran.oms.order.domain.enums.RejectionCode;
import com.dotran.oms.order.domain.model.Checkout;
import com.dotran.oms.order.domain.model.Order;
import com.dotran.oms.order.domain.valueobject.RejectionReason;
import com.dotran.oms.order.infrastructure.message.StockReplyConsumers;
import com.dotran.oms.order.support.ContractSchemaFiles;
import com.dotran.oms.order.support.Orders;
import com.dotran.oms.order.support.PostgresIT;
import com.dotran.oms.order.support.Sagas;
import com.dotran.oms.order.support.WalSlot;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

@DisplayName("by-key/expire on PostgreSQL: stored outcomes, tenancy, races with a placement")
class CheckoutExpiryIT extends PostgresIT {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final UUID PRODUCT = UUID.randomUUID();
    private static final RejectionReason EXPIRED = RejectionReason.checkout(RejectionCode.EXPIRED);

    @Autowired private ExpireCheckoutUseCase expire;
    @Autowired private PlaceCheckoutUseCase place;
    @Autowired private CheckoutRepository checkouts;
    @Autowired private CheckoutTransactions transactions;
    @Autowired private StockReplyConsumers stockReplies;

    private final UUID customer = UUID.randomUUID();
    private final UUID cart = UUID.randomUUID();
    private final ExecutorService pool = Executors.newFixedThreadPool(2);
    private WalSlot wal;

    @BeforeEach
    void slot() {
        wal = WalSlot.create(jdbc, "order_expiry_it");
    }

    @AfterEach
    void cleanUp() {
        pool.shutdownNow();
        wal.drop();
    }

    private ExpireCheckoutCmd key(UUID customerId, UUID cartId) {
        return new ExpireCheckoutCmd(CustomerId.of(customerId), CartId.of(cartId), 3);
    }

    private static ExpireCheckoutCmd key(Checkout c) {
        return new ExpireCheckoutCmd(c.customerId(), c.cartId(), c.cartVersion());
    }

    private List<WalSlot.Change> outboxInserts() {
        return wal.changes().stream().filter(c -> c.isOutbox() && "INSERT".equals(c.op())).toList();
    }

    private String row(UUID cartId) {
        return jdbc.queryForObject("SELECT row_to_json(c)::text FROM checkouts c WHERE cart_id = ?", String.class, cartId);
    }

    /** Waits until a session of this test waits for another transaction, so a race really is one. */
    private void awaitBlocked() throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (count("SELECT count(*) FROM pg_stat_activity WHERE datname = current_database() "
                + "AND wait_event_type = 'Lock'") == 0) {
            assertThat(System.nanoTime()).as("a session waits for the key").isLessThan(end);
            Thread.sleep(10);
        }
    }

    private enum End { COMMIT, ROLLBACK, ROLLBACK_AFTER_THE_SECOND_ENDED }

    /** Runs {@code first} in an open transaction and {@code second} against it until it waits; then the first ends. */
    private <T> T race(Runnable first, Callable<T> second, End howFirstEnds) throws Exception {
        CountDownLatch written = new CountDownLatch(1);
        CountDownLatch end = new CountDownLatch(1);
        Future<?> holder = pool.submit(() -> tx.executeWithoutResult(s -> {
            first.run();
            written.countDown();
            try {
                end.await(20, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            if (howFirstEnds != End.COMMIT) {
                s.setRollbackOnly();
            }
        }));
        try {
            assertThat(written.await(10, TimeUnit.SECONDS)).isTrue();
            Future<T> other = pool.submit(second);
            awaitBlocked();
            if (howFirstEnds == End.ROLLBACK_AFTER_THE_SECOND_ENDED) {
                return other.get(10, TimeUnit.SECONDS);
            }
            end.countDown();
            holder.get(10, TimeUnit.SECONDS);
            return other.get(10, TimeUnit.SECONDS);
        } finally {
            end.countDown();
            holder.get(10, TimeUnit.SECONDS);
        }
    }

    private PlaceCheckoutCmd command(String sku) {
        return command(sku, 3);
    }

    /** Its store and delivery quote are new; the quote was shown to the customer with the stub partner's fee. */
    private PlaceCheckoutCmd command(String sku, long cartVersion) {
        UUID merchant = UUID.randomUUID();
        UUID store = UUID.randomUUID();
        UUID quote = UUID.randomUUID();
        jdbc.update("INSERT INTO delivery_quotes (id, customer_id, merchant_id, store_id, fee, currency, quoted_at) "
                + "VALUES (?, ?, ?, ?, 25000, 'VND', now())", quote, customer, merchant, store);
        return PlaceCheckoutCmd.builder().eventId(EventId.of(UUID.randomUUID())).occurredAt(Instant.now())
                .customerId(CustomerId.of(customer)).cartId(CartId.of(cart)).cartVersion(cartVersion).requestedAt(Instant.now())
                .delivery(new PlaceCheckoutCmd.Delivery(new PlaceCheckoutCmd.Address("1 Le Loi", null, "Ben Nghe", "1",
                        "Ho Chi Minh", "VN", null), "Nguyen Van A", "0901234567"))
                .stores(List.of(new PlaceCheckoutCmd.Store(merchant, store, quote,
                        List.of(new PlaceCheckoutCmd.Line(UUID.randomUUID(), PRODUCT, sku, 1, null)))))
                .build();
    }

    /** The store's answer for {@code TS-M}: orderable, or closed. */
    private static StubQuotes store(boolean open) {
        return new StubQuotes(store -> new QuoteResult.Ok(new OrderQuote("ACTIVE", "VND", open,
                open ? List.of() : List.of("OUTSIDE_HOURS"), List.of(new OrderQuote.SkuQuote("TS-M", true, PRODUCT,
                "ACTIVE", "ACTIVE", "VND", "Tee", "M", new BigDecimal("25000"))), "HCM01", "Asia/Ho_Chi_Minh",
                LocalDate.of(2026, 11, 21), null, false, null, null, null)));
    }

    @Test
    @DisplayName("no row: EXPIRED stored, read back equal; asked again: the same answer, one row, nothing in the outbox")
    void storesOnce() {
        CheckoutOutcome first = expire.expire(key(customer, cart));
        assertThat(first.status()).isEqualTo(CheckoutStatus.EXPIRED);
        assertThat(first.reasons()).containsExactly(EXPIRED);
        assertThat(first.orders()).isEmpty();
        assertThat(expire.expire(key(customer, cart))).isEqualTo(first);

        Checkout stored = checkouts.findByKey(CartId.of(cart), 3, CustomerId.of(customer)).orElseThrow();
        assertThat(stored.id()).isEqualTo(first.checkoutId());
        assertThat(stored.contentHash()).isNull();
        assertThat(stored.causationId()).isNull();
        assertThat(count("SELECT count(*) FROM checkouts")).isEqualTo(1);
        assertThat(outboxInserts()).isEmpty();
    }

    @Test
    @DisplayName("PENDING, PLACED and REJECTED rows: the stored outcome with orders or reasons; the row is unchanged")
    void storedOutcomes() throws Exception {
        UUID merchant = UUID.randomUUID();
        Sagas.Placed two = Sagas.place(transactions, customer, merchant, UUID.randomUUID(), UUID.randomUUID());
        UUID cartOfTwo = two.checkout().cartId().getValue();
        String pending = row(cartOfTwo);
        assertThat(expire.expire(key(two.checkout()))).isEqualTo(new CheckoutOutcome(CheckoutStatus.PENDING,
                two.checkout().id(), List.of(), List.of()));
        assertThat(row(cartOfTwo)).isEqualTo(pending);

        for (Order o : two.orders()) {
            Sagas.deliver(stockReplies, Sagas.reserved(o));
        }
        String placed = row(cartOfTwo);
        CheckoutOutcome outcome = expire.expire(key(two.checkout()));
        assertThat(outcome.status()).isEqualTo(CheckoutStatus.PLACED);
        assertThat(outcome.reasons()).isEmpty();
        assertThat(outcome.orders()).extracting(CheckoutOutcome.PlacedOrder::orderId)
                .containsExactlyInAnyOrderElementsOf(two.orders().stream().map(o -> o.id().getValue()).toList());
        assertThat(outcome.orders()).allSatisfy(o -> {
            assertThat(o.merchantId()).isEqualTo(merchant);
            assertThat(o.orderNumber()).startsWith("HCM01-261121-");
            assertThat(o.storeId()).isEqualTo(two.orders().stream().filter(x -> x.id().getValue().equals(o.orderId()))
                    .findFirst().orElseThrow().storeId().getValue());
        });
        assertThat(row(cartOfTwo)).isEqualTo(placed);

        Sagas.Placed one = Sagas.place(transactions, customer, merchant, UUID.randomUUID());
        Sagas.deliver(stockReplies, Sagas.rejected(one.orders().get(0), "INSUFFICIENT_STOCK", "INSUFFICIENT_STOCK"));
        String rejectedRow = row(one.checkout().cartId().getValue());
        CheckoutOutcome rejected = expire.expire(key(one.checkout()));
        assertThat(row(one.checkout().cartId().getValue())).isEqualTo(rejectedRow);
        assertThat(rejected.status()).isEqualTo(CheckoutStatus.REJECTED);
        assertThat(rejected.orders()).isEmpty();
        assertThat(rejected.reasons()).isNotEmpty().allSatisfy(r ->
                assertThat(r.storeId()).isEqualTo(one.orders().get(0).storeId().getValue()));
    }

    @Test
    @DisplayName("another customer's key: not found, their row unchanged, nothing written")
    void otherCustomer() {
        Checkout theirs = Orders.pendingCheckout(UUID.randomUUID(), Orders.now());
        checkouts.insertIfAbsent(theirs);
        String before = row(theirs.cartId().getValue());
        assertThatThrownBy(() -> expire.expire(key(customer, theirs.cartId().getValue())))
                .isInstanceOf(NotFoundException.class);
        assertThat(row(theirs.cartId().getValue())).isEqualTo(before);
        assertThat(count("SELECT count(*) FROM checkouts")).isEqualTo(1);
        assertThat(outboxInserts()).isEmpty();
    }

    @Test
    @DisplayName("a placement holds the key and commits: expire waits, then answers PENDING; no EXPIRED row")
    void placementFirst() throws Exception {
        Checkout pending = Orders.pendingCheckout(customer, Orders.now());
        CheckoutOutcome outcome = race(() -> checkouts.insertIfAbsent(pending), () -> expire.expire(key(pending)),
                End.COMMIT);
        assertThat(outcome).isEqualTo(new CheckoutOutcome(CheckoutStatus.PENDING, pending.id(), List.of(), List.of()));
        assertThat(count("SELECT count(*) FROM checkouts WHERE status = 'PENDING'")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM checkouts")).isEqualTo(1);
    }

    @Test
    @DisplayName("a placement holds the key and rolls back: expire stores EXPIRED")
    void placementRolledBack() throws Exception {
        Checkout pending = Orders.pendingCheckout(customer, Orders.now());
        CheckoutOutcome outcome = race(() -> checkouts.insertIfAbsent(pending), () -> expire.expire(key(pending)),
                End.ROLLBACK);
        assertThat(outcome.status()).isEqualTo(CheckoutStatus.EXPIRED);
        assertThat(count("SELECT count(*) FROM checkouts WHERE id = ? AND status = 'EXPIRED'",
                outcome.checkoutId().getValue())).isEqualTo(1);
    }

    @Test
    @DisplayName("expire holds the key and commits: a placement, or a rejection, running at the same time answers EXPIRED")
    void expireFirst() throws Exception {
        for (boolean open : List.of(true, false)) {
            jdbc.execute("TRUNCATE TABLE checkouts CASCADE");
            quotes = store(open);
            // Control: on a free key this command really reaches the placement (open) or the stored rejection (closed).
            assertThat(place.place(command("TS-M", 4))).isEqualTo(open
                    ? PlaceCheckoutOutcome.PLACEMENT_STARTED : PlaceCheckoutOutcome.REJECTED_STORED);
            jdbc.execute("TRUNCATE TABLE checkouts, store_day_counters CASCADE");
            outboxInserts(); // consumed: the race's own messages are asserted alone
            expireWinsAgainstTheCommand();
        }
    }

    private void expireWinsAgainstTheCommand() throws Exception {
        Checkout expired = Checkout.expired(CustomerId.of(customer), CartId.of(cart), 3, Orders.now());
        PlaceCheckoutOutcome outcome = race(() -> checkouts.insertIfAbsent(expired),
                () -> place.place(command("TS-M")), End.COMMIT);
        assertThat(outcome).isEqualTo(PlaceCheckoutOutcome.REPUBLISHED);
        assertAnsweredExpired(expired.id().getValue());
    }

    @Test
    @DisplayName("two expire calls at once: one row, the same checkoutId for both")
    void twoExpires() throws Exception {
        CompletableFuture<CheckoutOutcome> first = new CompletableFuture<>();
        CheckoutOutcome second = race(() -> first.complete(expire.expire(key(customer, cart))),
                () -> expire.expire(key(customer, cart)), End.COMMIT);
        assertThat(second).isEqualTo(first.get());
        assertThat(count("SELECT count(*) FROM checkouts")).isEqualTo(1);
    }

    @Test
    @DisplayName("the key held for longer than 2 s: the lock timeout (55P03, a TRANSIENT failure: 503), nothing written; a retry works")
    void lockTimeout() throws Exception {
        Checkout pending = Orders.pendingCheckout(customer, Orders.now());
        Throwable failure = race(() -> checkouts.insertIfAbsent(pending), () -> {
            long start = System.nanoTime();
            Throwable t = catchThrowable(() -> expire.expire(key(pending)));
            assertThat(Duration.ofNanos(System.nanoTime() - start))
                    .isBetween(Duration.ofMillis(1500), Duration.ofSeconds(5));
            return t;
        }, End.ROLLBACK_AFTER_THE_SECOND_ENDED);
        assertThat(failure).isNotNull();
        assertThat(DbFailures.kind(failure)).isEqualTo(FailureKind.TRANSIENT);
        // The 2 s lock timeout, not the 3 s statement timeout (57014).
        assertThat(DbFailures.describe(failure)).contains("(55P03)");
        assertThat(count("SELECT count(*) FROM checkouts")).isZero();
        assertThat(expire.expire(key(pending)).status()).isEqualTo(CheckoutStatus.EXPIRED);
    }

    @Test
    @DisplayName("a PlaceCheckout after the expire, any content, any number of times: CheckoutRejected{EXPIRED}, no order")
    void lateCommand() throws Exception {
        quotes = store(true);
        UUID checkoutId = expire.expire(key(customer, cart)).checkoutId().getValue();
        String before = row(cart);
        assertThat(place.place(command("TS-M"))).isEqualTo(PlaceCheckoutOutcome.REPUBLISHED);
        assertAnsweredExpired(checkoutId);
        assertThat(place.place(command("OTHER"))).isEqualTo(PlaceCheckoutOutcome.REPUBLISHED);
        assertAnsweredExpired(checkoutId);
        assertThat(row(cart)).isEqualTo(before);
    }

    private void assertAnsweredExpired(UUID checkoutId) throws Exception {
        assertThat(count("SELECT count(*) FROM orders")).isZero();
        assertThat(count("SELECT count(*) FROM store_day_counters")).isZero();
        List<WalSlot.Change> inserts = outboxInserts();
        assertThat(inserts).hasSize(1);
        JsonNode reply = JSON.readTree(inserts.get(0).payload());
        assertThat(ContractSchemaFiles.validate("CheckoutRejected", reply)).isEmpty();
        assertThat(reply.get("checkoutId").asText()).isEqualTo(checkoutId.toString());
        assertThat(reply.get("reasons")).hasSize(1);
        assertThat(reply.get("reasons").get(0).get("code").asText()).isEqualTo("EXPIRED");
    }
}
