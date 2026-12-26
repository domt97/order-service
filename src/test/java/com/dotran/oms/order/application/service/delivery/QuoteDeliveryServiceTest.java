package com.dotran.oms.order.application.service.delivery;

import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.core.exception.ValidationException;
import com.dotran.oms.order.application.client.DeliveryPartnerClient;
import com.dotran.oms.order.application.client.OrderQuoteClient;
import com.dotran.oms.order.application.command.checkout.PlaceCheckoutCmd;
import com.dotran.oms.order.application.command.delivery.QuoteDeliveryCmd;
import com.dotran.oms.order.application.command.delivery.QuoteDeliveryCmd.Store;
import com.dotran.oms.order.application.config.DeliveryQuoteProperties;
import com.dotran.oms.order.application.dto.delivery.StoreDeliveryQuote;
import com.dotran.oms.order.application.dto.quote.OrderQuote;
import com.dotran.oms.order.application.dto.quote.QuoteResult;
import com.dotran.oms.order.application.dto.quote.StoreAddress;
import com.dotran.oms.order.application.metrics.DeliveryQuoteMetrics;
import com.dotran.oms.order.application.service.delivery.DeliveryQuoteTransactions.ShownFee;
import com.dotran.oms.order.domain.enums.DeliveryQuoteOutcome;
import com.dotran.oms.order.domain.valueobject.DeliveryFee;
import com.dotran.oms.order.support.Checkouts;
import com.dotran.oms.order.support.MutableClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static com.dotran.oms.order.support.Checkouts.NOW;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("QuoteDeliveryService")
class QuoteDeliveryServiceTest {

    private static final CustomerId CUSTOMER = CustomerId.of(Checkouts.CUSTOMER);
    private static final PlaceCheckoutCmd.Address ADDRESS = Checkouts.delivery().address();
    private static final StoreAddress PICK_UP = new StoreAddress("5 Hai Ba Trung", null, null, null, null, "HCM", "VN", null);
    private static final DeliveryFee FEE = new DeliveryFee(new BigDecimal("25000"), "VND");
    private static final Store A = new Store(UUID.randomUUID(), UUID.randomUUID());
    private static final Store B = new Store(UUID.randomUUID(), UUID.randomUUID());
    private static final Store C = new Store(UUID.randomUUID(), UUID.randomUUID());

    @Mock private OrderQuoteClient stores;
    @Mock private DeliveryPartnerClient partner;
    @Mock private DeliveryQuoteTransactions transactions;
    @Mock private DeliveryQuoteMetrics metrics;

    private final MutableClock clock = new MutableClock(NOW);

    @BeforeEach
    void everyStoreDelivers() {
        when(stores.quote(any(), any(), anyList(), any())).thenReturn(store("VND"));
        when(partner.quote(any(), any(), any(), any())).thenReturn(new DeliveryPartnerClient.Fee(FEE));
        when(transactions.store(any(), anyList(), any())).thenAnswer(call -> ids(call.getArgument(1)));
    }

    private static Map<UUID, UUID> ids(List<ShownFee> fees) {
        return fees.stream().collect(Collectors.toMap(ShownFee::storeId, f -> quoteId(f.storeId())));
    }

    private static UUID quoteId(UUID storeId) {
        return new UUID(1, storeId.getLeastSignificantBits());
    }

    private QuoteDeliveryService service(boolean enabled, Clock clock) {
        return new QuoteDeliveryService(stores, partner, transactions,
                new DeliveryQuoteProperties(enabled, null, null, null, null, null), metrics, clock);
    }

    private List<StoreDeliveryQuote> quote(Store... stores) {
        return service(true, clock).quote(new QuoteDeliveryCmd(CUSTOMER, ADDRESS, List.of(stores)));
    }

    private static QuoteResult store(String currency) {
        return new QuoteResult.Ok(new OrderQuote("ACTIVE", currency, true, List.of(), List.of(), "HCM01",
                "Asia/Ho_Chi_Minh", null, null, false, null, "Shop", PICK_UP));
    }

    private void answers(Store store, QuoteResult result) {
        when(stores.quote(eq(store.merchantId()), eq(store.storeId()), anyList(), any())).thenReturn(result);
    }

    @Test
    @DisplayName("a fee per store in the order asked: order-quote without SKUs, both addresses and the currency to the partner, one write")
    void quoted() {
        assertThat(quote(B, A)).containsExactly(
                StoreDeliveryQuote.quoted(B.storeId(), quoteId(B.storeId()), FEE),
                StoreDeliveryQuote.quoted(A.storeId(), quoteId(A.storeId()), FEE));
        verify(stores).quote(A.merchantId(), A.storeId(), List.of(), Duration.ofSeconds(5));
        verify(partner, times(2)).quote(PICK_UP, ADDRESS, "VND", Duration.ofSeconds(5));
        verify(transactions).store(CUSTOMER, List.of(new ShownFee(B.merchantId(), B.storeId(), FEE),
                new ShownFee(A.merchantId(), A.storeId(), FEE)), NOW);
        verify(metrics, times(2)).answered(DeliveryQuoteOutcome.QUOTED);
    }

    @Test
    @DisplayName("each code: unknown store, no currency, no fee → DELIVERY_UNAVAILABLE; no answer, busy, 400 → STORE_UNAVAILABLE")
    void codes() {
        answers(A, new QuoteResult.NotFound());
        assertThat(quote(A, B)).extracting(StoreDeliveryQuote::outcome)
                .containsExactly(DeliveryQuoteOutcome.DELIVERY_UNAVAILABLE, DeliveryQuoteOutcome.QUOTED);
        for (String currency : new String[]{null, "XAU", "dong"}) {
            answers(A, store(currency));
            assertThat(quote(A)).as(currency).containsExactly(
                    StoreDeliveryQuote.unavailable(A.storeId(), DeliveryQuoteOutcome.DELIVERY_UNAVAILABLE));
        }
        for (QuoteResult none : List.of(new QuoteResult.Unavailable("HTTP 500"), new QuoteResult.Busy(),
                new QuoteResult.BadRequest())) {
            answers(A, none);
            assertThat(quote(A)).as(none.toString()).containsExactly(
                    StoreDeliveryQuote.unavailable(A.storeId(), DeliveryQuoteOutcome.STORE_UNAVAILABLE));
        }
        answers(A, store("USD"));
        when(partner.quote(any(), any(), eq("USD"), any())).thenReturn(new DeliveryPartnerClient.Unavailable("no fee"));
        assertThat(quote(A)).extracting(StoreDeliveryQuote::outcome)
                .containsExactly(DeliveryQuoteOutcome.DELIVERY_UNAVAILABLE);
        // A fee in another currency than the store's is no fee.
        when(partner.quote(any(), any(), eq("USD"), any())).thenReturn(new DeliveryPartnerClient.Fee(FEE));
        assertThat(quote(A)).extracting(StoreDeliveryQuote::outcome)
                .containsExactly(DeliveryQuoteOutcome.DELIVERY_UNAVAILABLE);
        // Only the first request had a fee to write.
        verify(transactions, times(1)).store(any(), anyList(), any());
    }

    @Test
    @DisplayName("a wrong shape is refused before the flag, off is refused before any call; the message holds no value")
    void order() {
        QuoteDeliveryService off = service(false, clock);
        PlaceCheckoutCmd.Address secret = new PlaceCheckoutCmd.Address("zz81".repeat(64), null, null, null, " ", "vn", null);
        List<Store> eleven = Collections.nCopies(11, 0).stream().map(i -> new Store(UUID.randomUUID(), UUID.randomUUID())).toList();
        List<Store> withNull = new ArrayList<>();
        withNull.add(null);
        for (QuoteDeliveryCmd bad : List.of(new QuoteDeliveryCmd(CUSTOMER, null, List.of(A)),
                new QuoteDeliveryCmd(CUSTOMER, secret, List.of(A)),
                new QuoteDeliveryCmd(CUSTOMER, ADDRESS, null), new QuoteDeliveryCmd(CUSTOMER, ADDRESS, List.of()),
                new QuoteDeliveryCmd(CUSTOMER, ADDRESS, eleven), new QuoteDeliveryCmd(CUSTOMER, ADDRESS, withNull),
                new QuoteDeliveryCmd(CUSTOMER, ADDRESS, List.of(new Store(null, UUID.randomUUID()))),
                new QuoteDeliveryCmd(CUSTOMER, ADDRESS, List.of(new Store(UUID.randomUUID(), null))),
                new QuoteDeliveryCmd(CUSTOMER, ADDRESS, List.of(A, new Store(B.merchantId(), A.storeId()))))) {
            assertThatThrownBy(() -> off.quote(bad)).isInstanceOf(ValidationException.class)
                    .message().doesNotContain("zz81");
        }
        assertThatThrownBy(() -> off.quote(new QuoteDeliveryCmd(CUSTOMER, secret, List.of(A))))
                .hasMessageEndingWith("line1, city, country");
        assertThatThrownBy(() -> off.quote(new QuoteDeliveryCmd(CUSTOMER, ADDRESS, List.of(A))))
                .isInstanceOf(DeliveryQuotesClosedException.class);
        verifyNoInteractions(stores, partner, transactions, metrics);
        assertThat(service(true, clock).quote(new QuoteDeliveryCmd(CUSTOMER, ADDRESS, eleven.subList(0, 10)))).hasSize(10);
    }

    @Test
    @DisplayName("no call with less than 1 s left: exactly 1 s is still asked, 1 ms less is STORE_UNAVAILABLE; the rest keep their fee")
    void budget() {
        when(stores.quote(any(), eq(A.storeId()), anyList(), any())).thenAnswer(call -> {
            clock.advance(Duration.ofSeconds(4));
            return store("VND");
        });
        when(stores.quote(any(), eq(B.storeId()), anyList(), any())).thenAnswer(call -> {
            clock.advance(Duration.ofMillis(1));
            return store("VND");
        });
        assertThat(quote(A, B, C)).extracting(StoreDeliveryQuote::outcome).containsExactly(DeliveryQuoteOutcome.QUOTED,
                DeliveryQuoteOutcome.STORE_UNAVAILABLE, DeliveryQuoteOutcome.STORE_UNAVAILABLE);
        verify(stores).quote(B.merchantId(), B.storeId(), List.of(), Duration.ofSeconds(1));
        verify(stores, never()).quote(any(), eq(C.storeId()), anyList(), any());
        verify(partner, times(1)).quote(any(), any(), any(), any());
        verify(transactions).store(CUSTOMER, List.of(new ShownFee(A.merchantId(), A.storeId(), FEE)), clock.instant());
    }

    @Test
    @DisplayName("requests in parallel: never two order-quote calls at once, and all are answered")
    void oneCallAtATime() throws Exception {
        AtomicInteger running = new AtomicInteger();
        AtomicInteger most = new AtomicInteger();
        when(stores.quote(any(), any(), anyList(), any())).thenAnswer(call -> {
            most.accumulateAndGet(running.incrementAndGet(), Math::max);
            Thread.sleep(20);
            running.decrementAndGet();
            return store("VND");
        });
        QuoteDeliveryService service = service(true, Clock.systemUTC());
        ExecutorService pool = Executors.newFixedThreadPool(5);
        try {
            List<Future<List<StoreDeliveryQuote>>> answers = new ArrayList<>();
            for (int i = 0; i < 5; i++) {
                answers.add(pool.submit(() -> service.quote(new QuoteDeliveryCmd(CUSTOMER, ADDRESS, List.of(A, B)))));
            }
            for (Future<List<StoreDeliveryQuote>> answer : answers) {
                assertThat(answer.get(10, TimeUnit.SECONDS)).extracting(StoreDeliveryQuote::outcome)
                        .containsOnly(DeliveryQuoteOutcome.QUOTED);
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(most).hasValue(1);
    }

    @Test
    @DisplayName("the 11th request is refused at once while 10 are in their write; places come back, also after a failure")
    void inProgress() throws Exception {
        CountDownLatch writing = new CountDownLatch(10);
        CountDownLatch finish = new CountDownLatch(1);
        when(transactions.store(any(), anyList(), any())).thenAnswer(call -> {
            writing.countDown();
            finish.await(10, TimeUnit.SECONDS);
            throw new IllegalStateException("the write fails");
        });
        QuoteDeliveryService service = service(true, Clock.systemUTC());
        QuoteDeliveryCmd cmd = new QuoteDeliveryCmd(CUSTOMER, ADDRESS, List.of(A));
        ExecutorService pool = Executors.newFixedThreadPool(10);
        try {
            List<Future<?>> requests = new ArrayList<>();
            for (int i = 0; i < 10; i++) {
                requests.add(pool.submit(() -> service.quote(cmd)));
            }
            assertThat(writing.await(10, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> service.quote(cmd)).isInstanceOf(DeliveryQuotesBusyException.class);
            verify(metrics).busy();
            finish.countDown();
            for (Future<?> request : requests) {
                assertThatThrownBy(() -> request.get(10, TimeUnit.SECONDS)).hasRootCauseMessage("the write fails");
            }
        } finally {
            finish.countDown();
            pool.shutdownNow();
        }
        org.mockito.Mockito.doAnswer(call -> ids(call.getArgument(1))).when(transactions).store(any(), anyList(), any());
        assertThat(service.quote(cmd)).hasSize(1);
    }

    @Test
    @DisplayName("a time of the write, not of the start: the fee was shown when the answer left")
    void quotedAt() {
        when(stores.quote(any(), any(), anyList(), any())).thenAnswer(call -> {
            clock.advance(Duration.ofSeconds(2));
            return store("VND");
        });
        quote(A);
        ArgumentCaptor<java.time.Instant> at = ArgumentCaptor.forClass(java.time.Instant.class);
        verify(transactions).store(any(), anyList(), at.capture());
        assertThat(at.getValue()).isEqualTo(NOW.plusSeconds(2));
    }
}
