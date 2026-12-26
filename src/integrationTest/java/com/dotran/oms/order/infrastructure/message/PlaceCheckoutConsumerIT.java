package com.dotran.oms.order.infrastructure.message;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.OrderId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.order.application.command.order.StoreOrderRef;
import com.dotran.oms.order.application.dto.quote.OrderQuote;
import com.dotran.oms.order.application.dto.quote.QuoteResult;
import com.dotran.oms.order.application.repository.StoreOrderViewRepository;
import com.dotran.oms.order.support.ContractSchemaFiles;
import com.dotran.oms.order.support.PostgresIT;
import com.dotran.oms.order.support.WalSlot;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.logging.LogLevel;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The listener method on the real services and Postgres (no broker): JSON record in → checkout row and the reply as
 * Debezium would read it from the WAL. The order-quote client is a stub.
 */
class PlaceCheckoutConsumerIT extends PostgresIT {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final UUID STORE = UUID.fromString("00000000-0000-0000-0000-00000000b001");
    private static final UUID PRODUCT = UUID.fromString("00000000-0000-0000-0000-00000000d001");

    @Autowired
    private PlaceCheckoutConsumer consumer;

    @Autowired
    private StoreOrderViewRepository views;

    private WalSlot wal;

    @BeforeEach
    void slot() {
        wal = WalSlot.create(jdbc, "order_consumer_it");
        shownFee("25000");
    }

    @AfterEach
    void dropSlot() {
        wal.drop();
    }

    private static String message(UUID cart, String sku) {
        return """
                {"eventId":"%s","eventType":"PlaceCheckout","occurredAt":"%s",
                 "customerId":"00000000-0000-0000-0000-00000000c001","cartId":"%s","cartVersion":3,"requestedAt":"%s",
                 "delivery":{"address":{"line1":"1 Le Loi","city":"Ho Chi Minh","country":"VN"},
                             "recipientName":"Nguyen Van A","phone":"0901234567"},
                 "stores":[{"merchantId":"00000000-0000-0000-0000-00000000a001","storeId":"%s",
                            "quoteId":"00000000-0000-0000-0000-0000000e0001",
                            "lines":[{"lineId":"00000000-0000-0000-0000-0000000f0001","productId":"%s",
                                      "sku":%s,"quantity":1}]}]}
                """.formatted(UUID.randomUUID(), Instant.now(), cart, Instant.now(), STORE, PRODUCT,
                JSON.valueToTree(sku).toString());
    }

    /** The message's quote: this fee was shown to its customer for its store. */
    private void shownFee(String amount) {
        jdbc.update("INSERT INTO delivery_quotes (id, customer_id, merchant_id, store_id, fee, currency, quoted_at) VALUES ("
                + "'00000000-0000-0000-0000-0000000e0001', '00000000-0000-0000-0000-00000000c001', "
                + "'00000000-0000-0000-0000-00000000a001', ?, CAST(? AS numeric), 'VND', now())", STORE, amount);
    }

    private void consume(UUID cart, String value) throws Exception {
        consumer.consume(new ConsumerRecord<>("PlaceCheckout", 0, 0L, cart.toString(), value));
    }

    private static QuoteResult closed() {
        return new QuoteResult.Ok(new OrderQuote("ACTIVE", "VND", false, List.of("OUTSIDE_HOURS"),
                List.of(new OrderQuote.SkuQuote("TS-M", true, PRODUCT, "ACTIVE", "ACTIVE", "VND", "Tee", "M", new java.math.BigDecimal("25000"))), "HCM01", "Asia/Ho_Chi_Minh", java.time.LocalDate.of(2026, 11, 16), null, false, null, null, null));
    }

    /** The CheckoutRejected / CheckoutPlaced rows as Debezium would read them. */
    private List<JsonNode> replies() throws Exception {
        return outbox(wal.changes(), "CheckoutRejected", "CheckoutPlaced");
    }

    /** Outbox inserts of the given types among {@code changes} (WalSlot.changes() consumes the slot: read it once). */
    private static List<JsonNode> outbox(List<WalSlot.Change> changes, String... types) throws Exception {
        List<JsonNode> out = new java.util.ArrayList<>();
        for (WalSlot.Change change : changes) {
            if (change.isOutbox() && "INSERT".equals(change.op())) {
                for (String type : types) {
                    if (change.data().contains("event_type[character varying]:'" + type + "'")) {
                        out.add(JSON.readTree(change.payload()));
                    }
                }
            }
        }
        return out;
    }

    @Test
    @DisplayName("closed store → REJECTED row + one CheckoutRejected keyed by cartId; a copy → same reasons, new eventId")
    void rejectedThenRepublished() throws Exception {
        quotes = new StubQuotes(store -> closed());
        UUID cart = UUID.randomUUID();
        String value = message(cart, "TS-M");
        consume(cart, value);
        consume(cart, value.replaceFirst("\"eventId\":\"[0-9a-f-]+\"", "\"eventId\":\"" + UUID.randomUUID() + "\""));

        assertThat(count("SELECT count(*) FROM checkouts WHERE cart_id = ? AND status = 'REJECTED'", cart)).isEqualTo(1);
        List<WalSlot.Change> inserts = wal.changes().stream()
                .filter(c -> c.isOutbox() && "INSERT".equals(c.op())).toList();
        assertThat(inserts).hasSize(2);
        assertThat(inserts).allSatisfy(c -> assertThat(c.data()).contains("aggregate_id[uuid]:'" + cart + "'"));
        JsonNode first = JSON.readTree(inserts.get(0).payload());
        JsonNode second = JSON.readTree(inserts.get(1).payload());
        assertThat(ContractSchemaFiles.validate("CheckoutRejected", first)).isEmpty();
        assertThat(second.get("reasons")).isEqualTo(first.get("reasons"));
        assertThat(second.get("checkoutId")).isEqualTo(first.get("checkoutId"));
        assertThat(second.get("eventId")).isNotEqualTo(first.get("eventId"));
        assertThat(first.get("reasons").get(0).get("code").asText()).isEqualTo("STORE_CLOSED");
    }

    @Test
    @DisplayName("an open store and a matching SKU → PENDING checkout, one order, one ReserveStock in the WAL, no reply")
    void placementStarted() throws Exception {
        quotes = new StubQuotes(store -> new QuoteResult.Ok(new OrderQuote("ACTIVE", "VND", true, List.of(),
                List.of(new OrderQuote.SkuQuote("TS-M", true, PRODUCT, "ACTIVE", "ACTIVE", "VND", "Tee", "M", new java.math.BigDecimal("25000"))), "HCM01", "Asia/Ho_Chi_Minh", java.time.LocalDate.of(2026, 11, 16), null, false, null, "Ben Thanh", null)));
        UUID cart = UUID.randomUUID();
        consume(cart, message(cart, "TS-M"));
        assertThat(count("SELECT count(*) FROM checkouts WHERE cart_id = ? AND status = 'PENDING'", cart)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM orders o JOIN checkouts c ON c.id = o.checkout_id "
                + "WHERE c.cart_id = ? AND o.status = 'PENDING' AND o.stock_state = 'RESERVE_SENT'", cart)).isEqualTo(1);
        assertThat(jdbc.queryForMap("SELECT store_name, delivery_fee_amount, delivery_fee_currency, items_total FROM orders"))
                .containsEntry("store_name", "Ben Thanh").containsEntry("delivery_fee_currency", "VND")
                .hasEntrySatisfying("delivery_fee_amount", fee -> assertThat((java.math.BigDecimal) fee)
                        .isEqualByComparingTo("25000"))
                .hasEntrySatisfying("items_total", total -> assertThat((java.math.BigDecimal) total)
                        .isEqualByComparingTo("25000"));
        List<WalSlot.Change> changes = wal.changes();
        assertThat(outbox(changes, "CheckoutRejected", "CheckoutPlaced")).isEmpty();
        List<JsonNode> reserves = outbox(changes, "ReserveStock");
        assertThat(reserves).singleElement().satisfies(r -> {
            assertThat(ContractSchemaFiles.validate("ReserveStock", r)).isEmpty();
            assertThat(r.get("storeId").asText()).isEqualTo(STORE.toString());
            assertThat(r.toString()).doesNotContain("Nguyen", "0901234567", "Le Loi");
        });
        assertThat(changes.stream().filter(c -> c.isOutbox() && "INSERT".equals(c.op())))
                .singleElement().satisfies(c -> assertThat(c.data())
                        .contains("merchant_id[uuid]:'00000000-0000-0000-0000-00000000a001'"));

        // A copy while PENDING: nothing new written or sent.
        consume(cart, message(cart, "TS-M")); // new eventId, same content
        assertThat(count("SELECT count(*) FROM orders")).isEqualTo(1);
    }

    @Test
    @DisplayName("30,000 was shown, it is 25,000 now → DELIVERY_FEE_CHANGED with 25,000; a copy after a new price gets the same answer")
    void feeChanged() throws Exception {
        jdbc.update("UPDATE delivery_quotes SET fee = 30000");
        UUID cart = UUID.randomUUID();
        String value = message(cart, "TS-M");
        consume(cart, value);
        jdbc.update("UPDATE delivery_quotes SET fee = 25000");
        consume(cart, value.replaceFirst("\"eventId\":\"[0-9a-f-]+\"", "\"eventId\":\"" + UUID.randomUUID() + "\""));

        assertThat(count("SELECT count(*) FROM orders")).isZero();
        assertThat(jdbc.queryForObject("SELECT reasons->0->'deliveryFee'->>'amount' FROM checkouts WHERE cart_id = ?",
                String.class, cart)).isEqualTo("25000");
        List<JsonNode> replies = replies();
        assertThat(replies).hasSize(2).allSatisfy(r -> {
            assertThat(ContractSchemaFiles.validate("CheckoutRejected", r)).isEmpty();
            assertThat(r.get("reasons").toString()).contains("\"code\":\"DELIVERY_FEE_CHANGED\"")
                    .contains("\"amount\":25000");
        });
        assertThat(replies.get(1).get("reasons")).isEqualTo(replies.get(0).get("reasons"));
    }

    @Test
    @DisplayName("a SKU with NUL → INVALID_REQUEST stored and published (no JSONB error), the SKU text not in it")
    void nulSku() throws Exception {
        UUID cart = UUID.randomUUID();
        consume(cart, message(cart, "TS\u0000M"));
        assertThat(count("SELECT count(*) FROM checkouts WHERE cart_id = ?", cart)).isEqualTo(1);
        List<JsonNode> replies = replies();
        assertThat(replies).singleElement().satisfies(r -> {
            assertThat(r.get("reasons").get(0).get("code").asText()).isEqualTo("INVALID_REQUEST");
            assertThat(r.get("reasons").get(0).has("sku")).isFalse();
        });
    }

    @Test
    @DisplayName("a 100-code-point emoji SKU passes intake; unknown to the store → UNKNOWN_SKU with its text, stored and re-sent")
    void emojiSkuUnknown() throws Exception {
        String sku = "\uD83D\uDE00".repeat(100);
        quotes = new StubQuotes(store -> new QuoteResult.Ok(new OrderQuote("ACTIVE", "VND", true, List.of(),
                List.of(new OrderQuote.SkuQuote(sku, false, null, null, null, null, null, null, null)), "HCM01", "Asia/Ho_Chi_Minh", java.time.LocalDate.of(2026, 11, 16), null, false, null, null, null)));
        UUID cart = UUID.randomUUID();
        String value = message(cart, sku);
        consume(cart, value);
        consume(cart, value.replaceFirst("\"eventId\":\"[0-9a-f-]+\"", "\"eventId\":\"" + UUID.randomUUID() + "\""));

        assertThat(count("SELECT count(*) FROM checkouts WHERE cart_id = ? AND status = 'REJECTED'", cart)).isEqualTo(1);
        List<JsonNode> replies = replies();
        assertThat(replies).hasSize(2);
        for (JsonNode reply : replies) {
            assertThat(ContractSchemaFiles.validate("CheckoutRejected", reply)).isEmpty();
            assertThat(reply.get("reasons")).singleElement().satisfies(r -> {
                assertThat(r.get("code").asText()).isEqualTo("UNKNOWN_SKU");
                assertThat(r.get("sku").asText()).isEqualTo(sku);
            });
        }
        assertThat(jdbc.queryForObject("SELECT reasons->0->>'sku' FROM checkouts WHERE cart_id = ?", String.class, cart))
                .isEqualTo(sku);
    }

    @Test
    @DisplayName("two copies at once, same content: one row, two replies with the same reasons and checkoutId")
    void raceSameContent() throws Exception {
        CountDownLatch bothQuoting = new CountDownLatch(2);
        quotes = new StubQuotes(store -> {
            bothQuoting.countDown();
            await(bothQuoting);
            return closed();
        });
        UUID cart = UUID.randomUUID();
        String value = message(cart, "TS-M");
        runTogether(() -> consume(cart, value), () -> consume(cart, value));

        assertThat(count("SELECT count(*) FROM checkouts WHERE cart_id = ?", cart)).isEqualTo(1);
        List<JsonNode> replies = replies();
        assertThat(replies).hasSize(2);
        assertThat(replies.get(1).get("reasons")).isEqualTo(replies.get(0).get("reasons"));
        assertThat(replies.get(1).get("checkoutId")).isEqualTo(replies.get(0).get("checkoutId"));
    }

    @Test
    @DisplayName("two copies at once, different content: one row; the loser gets CONTENT_MISMATCH without checkoutId")
    void raceOtherContent() throws Exception {
        CountDownLatch bothQuoting = new CountDownLatch(2);
        quotes = new StubQuotes(store -> {
            bothQuoting.countDown();
            await(bothQuoting);
            return closed();
        });
        UUID cart = UUID.randomUUID();
        runTogether(() -> consume(cart, message(cart, "TS-M")), () -> consume(cart, message(cart, "TS-L")));

        assertThat(count("SELECT count(*) FROM checkouts WHERE cart_id = ?", cart)).isEqualTo(1);
        List<JsonNode> replies = replies();
        assertThat(replies).hasSize(2);
        assertThat(replies).filteredOn(r -> "CONTENT_MISMATCH".equals(r.get("reasons").get(0).get("code").asText()))
                .singleElement().satisfies(r -> assertThat(r.has("checkoutId")).isFalse());
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private interface Task {
        void run() throws Exception;
    }

    private static void runTogether(Task a, Task b) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> fa = pool.submit(() -> {
                a.run();
                return null;
            });
            Future<?> fb = pool.submit(() -> {
                b.run();
                return null;
            });
            fa.get(30, TimeUnit.SECONDS);
            fb.get(30, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
    }

    private static String withNote(String message, String note) {
        return message.replace("\"quantity\":1", "\"quantity\":1,\"note\":" + JSON.valueToTree(note));
    }

    private static QuoteResult openWithShirt() {
        return new QuoteResult.Ok(new OrderQuote("ACTIVE", "VND", true, List.of(), List.of(new OrderQuote.SkuQuote(
                "TS-M", true, PRODUCT, "ACTIVE", "ACTIVE", "VND", "Tee", "M", new java.math.BigDecimal("25000"))),
                "HN_Q1", "Asia/Ho_Chi_Minh", java.time.LocalDate.of(2026, 11, 16), null, false, null, null, null));
    }

    @Test
    @DisplayName("a note reaches the store's view as sent and no message; a copy changes nothing, another note is refused")
    void note() throws Exception {
        quotes = new StubQuotes(store -> openWithShirt());
        String note = " no ice \uD83D\uDE00 ";
        UUID cart = UUID.randomUUID();
        consume(cart, withNote(message(cart, "TS-M"), note));
        UUID order = jdbc.queryForObject("SELECT o.id FROM orders o JOIN checkouts c ON c.id = o.checkout_id "
                + "WHERE c.cart_id = ?", UUID.class, cart);
        List<JsonNode> reserves = outbox(wal.changes(), "ReserveStock");
        assertThat(reserves).singleElement()
                .satisfies(r -> assertThat(r.toString()).doesNotContain("no ice", "note"));

        consume(cart, withNote(message(cart, "TS-M"), note));
        assertThat(count("SELECT count(*) FROM orders")).isEqualTo(1);
        assertThat(wal.changes().stream().filter(WalSlot.Change::isOutbox)).isEmpty();

        // Another note, or none: another content of the same key.
        consume(cart, withNote(message(cart, "TS-M"), "with ice"));
        consume(cart, message(cart, "TS-M"));
        assertThat(replies()).hasSize(2).allSatisfy(r -> {
            assertThat(r.get("reasons").get(0).get("code").asText()).isEqualTo("CONTENT_MISMATCH");
            assertThat(r.toString()).doesNotContain("ice");
        });

        jdbc.update("UPDATE orders SET status = 'PLACED', stock_state = 'CONFIRMED', order_seq = 1, "
                + "order_number = 'HN_Q1-261116-001', confirmed_at = now(), accept_due_at = now() + INTERVAL '5 minutes' "
                + "WHERE id = ?", order);
        var view = inTx(() -> views.find(new StoreOrderRef(
                MerchantId.of(UUID.fromString("00000000-0000-0000-0000-00000000a001")), StoreId.of(STORE),
                OrderId.of(order)))).orElseThrow();
        assertThat(view.lines()).singleElement().satisfies(l -> assertThat(l.note()).isEqualTo(note));
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    @DisplayName("a placement with the root logger at TRACE prints neither the note nor the delivery data")
    void nothingPersonalLogged(CapturedOutput output) throws Exception {
        quotes = new StubQuotes(store -> openWithShirt());
        LoggingSystem logging = LoggingSystem.get(getClass().getClassLoader());
        String[] pinned = {"org.springframework.jdbc.core", "org.postgresql"};
        UUID cart = UUID.randomUUID();
        try {
            logging.setLogLevel(LoggingSystem.ROOT_LOGGER_NAME, LogLevel.TRACE);
            consume(cart, withNote(message(cart, "TS-M"), "call my sister"));
            assertThat(count("SELECT count(*) FROM order_lines WHERE note = 'call my sister'")).isEqualTo(1);
            assertThat(output.getAll()).as("TRACE is on").contains("PLACEMENT_STARTED").contains(" TRACE ")
                    .doesNotContain("sister", "Le Loi", "Nguyen", "0901234567");

            // The control, one logger at a time: the same placement does print the bind values without its pin.
            for (String logger : pinned) {
                int before = output.getAll().length();
                logging.setLogLevel(logger, LogLevel.TRACE);
                UUID other = UUID.randomUUID();
                consume(other, withNote(message(other, "TS-M"), "call my brother"));
                logging.setLogLevel(logger, LogLevel.INFO);
                assertThat(output.getAll().substring(before)).as(logger).contains("call my brother", "0901234567");
            }
        } finally {
            for (String logger : pinned) {
                logging.setLogLevel(logger, LogLevel.INFO);
            }
            logging.setLogLevel(LoggingSystem.ROOT_LOGGER_NAME, LogLevel.INFO);
        }
    }
}
