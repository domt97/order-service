package com.dotran.oms.order.application.service.checkout;

import com.dotran.oms.core.domain.id.EventId;
import com.dotran.oms.order.application.client.DeliveryPartnerClient;
import com.dotran.oms.order.application.client.OrderQuoteClient;
import com.dotran.oms.order.application.command.checkout.PlaceCheckoutCmd;
import com.dotran.oms.order.application.config.CheckoutProperties;
import com.dotran.oms.order.application.config.DeliveryQuoteProperties;
import com.dotran.oms.order.application.config.StockSagaProperties;
import com.dotran.oms.order.application.dto.quote.OrderQuote;
import com.dotran.oms.order.application.dto.quote.QuoteResult;
import com.dotran.oms.order.application.event.CheckoutRejectedEvent;
import com.dotran.oms.order.application.event.CheckoutReplyFactory;
import com.dotran.oms.order.application.event.OutboxMessage;
import com.dotran.oms.order.application.metrics.SagaMetrics;
import com.dotran.oms.order.application.repository.CheckoutRepository;
import com.dotran.oms.order.application.repository.DeliveryQuoteRepository.ShownQuote;
import com.dotran.oms.order.application.service.checkout.CheckoutTransactions.Lookup;
import com.dotran.oms.order.application.service.checkout.CheckoutTransactions.PlaceResult;
import com.dotran.oms.order.application.usecase.checkout.PlaceCheckoutUseCase.PlaceCheckoutOutcome;
import com.dotran.oms.order.common.id.CheckoutId;
import com.dotran.oms.order.domain.enums.CheckoutStatus;
import com.dotran.oms.order.domain.enums.RejectionCode;
import com.dotran.oms.order.domain.model.Checkout;
import com.dotran.oms.order.domain.valueobject.DeliveryFee;
import com.dotran.oms.order.domain.valueobject.PlacementPlan;
import com.dotran.oms.order.domain.valueobject.RejectionReason;
import com.dotran.oms.order.support.Checkouts;
import com.dotran.oms.order.support.MutableClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static com.dotran.oms.order.support.Checkouts.NOW;
import static com.dotran.oms.order.support.Checkouts.PRODUCT;
import static com.dotran.oms.order.support.Checkouts.STORE;
import static com.dotran.oms.order.support.Checkouts.line;
import static com.dotran.oms.order.support.Checkouts.store;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("PlaceCheckoutService")
class PlaceCheckoutServiceTest {

    @Mock private CheckoutRepository checkoutRepository;
    @Mock private CheckoutTransactions transactions;
    @Mock private OrderQuoteClient orderQuoteClient;
    @Mock private DeliveryPartnerClient partner;
    @Mock private SagaMetrics metrics;

    private static final DeliveryFee FEE = new DeliveryFee(new BigDecimal("25000"), "VND");
    private static final UUID QUOTE = store(STORE).quoteId();
    /** What delivery_quotes holds for the customer: by default the partner's fee, shown a minute ago. */
    private List<ShownQuote> shown = List.of(new ShownQuote(QUOTE, Checkouts.MERCHANT, STORE, FEE, NOW.minusSeconds(60)));
    private Set<UUID> askedQuotes;

    private final MutableClock clock = new MutableClock(NOW);
    private PlaceCheckoutService service;

    @BeforeEach
    void setUp() {
        CheckoutProperties properties = new CheckoutProperties(Duration.ofMinutes(10), Duration.ofSeconds(30),
                Duration.ofSeconds(20));
        service = new PlaceCheckoutService(checkoutRepository, transactions, new PlaceCheckoutValidator(properties),
                new QuoteReasonMapper(), feeCheck(), orderQuoteClient, new CheckoutReplyFactory(), new PlacementPlanner(),
                metrics, properties, StockSagaProperties.defaults(), clock, clock::advance);
        lenient().when(transactions.lookup(any(), anyLong(), any(), any())).thenAnswer(i -> {
            askedQuotes = i.getArgument(3);
            return new Lookup(checkoutRepository.findByKey(i.getArgument(0), i.getArgument(1), i.getArgument(2)), shown);
        });
        lenient().when(partner.quote(any(), any(), any(), any())).thenReturn(new DeliveryPartnerClient.Fee(FEE));
    }

    private DeliveryFeeCheck feeCheck() {
        return new DeliveryFeeCheck(partner, new DeliveryQuoteProperties(null, null, null, null, null, null));
    }

    private static QuoteResult closedStore() {
        return new QuoteResult.Ok(new OrderQuote("ACTIVE", "VND", false, List.of("OUTSIDE_HOURS"),
                List.of(new OrderQuote.SkuQuote("TS-M", true, PRODUCT, "ACTIVE", "ACTIVE", "VND", "Tee", "M", new java.math.BigDecimal("25000"))), "HCM01", "Asia/Ho_Chi_Minh", java.time.LocalDate.of(2026, 11, 16), null, false, null, null, null));
    }

    private static QuoteResult openStore() {
        return new QuoteResult.Ok(new OrderQuote("ACTIVE", "VND", true, List.of(),
                List.of(new OrderQuote.SkuQuote("TS-M", true, PRODUCT, "ACTIVE", "ACTIVE", "VND", "Tee", "M", new java.math.BigDecimal("25000"))), "HCM01", "Asia/Ho_Chi_Minh", java.time.LocalDate.of(2026, 11, 16), null, false, null, null, null));
    }

    private static Checkout stored(PlaceCheckoutCmd cmd, CheckoutStatus status, RejectionCode code) {
        return new Checkout(CheckoutId.newId(), cmd.customerId(), cmd.cartId(), cmd.cartVersion(), status,
                ContentHash.of(cmd), List.of(RejectionReason.store(code, STORE)), EventId.of(UUID.randomUUID()),
                cmd.requestedAt(), NOW.minusSeconds(60), null, null, NOW.minusSeconds(60));
    }

    private static CheckoutRejectedEvent payload(OutboxMessage message) {
        return (CheckoutRejectedEvent) message.payload();
    }

    @Test
    @DisplayName("a closed store: REJECTED row and one CheckoutRejected with the checkoutId, in one call")
    void rejectedStored() {
        PlaceCheckoutCmd cmd = Checkouts.valid().build();
        when(checkoutRepository.findByKey(cmd.cartId(), 3, cmd.customerId())).thenReturn(Optional.empty());
        when(orderQuoteClient.quote(eq(Checkouts.MERCHANT), eq(STORE), eq(List.of("TS-M")), any())).thenReturn(closedStore());
        when(transactions.storeOutcome(any(), any())).thenReturn(true);

        assertThat(service.place(cmd)).isEqualTo(PlaceCheckoutOutcome.REJECTED_STORED);

        ArgumentCaptor<Checkout> row = ArgumentCaptor.forClass(Checkout.class);
        ArgumentCaptor<OutboxMessage> reply = ArgumentCaptor.forClass(OutboxMessage.class);
        verify(transactions).storeOutcome(row.capture(), reply.capture());
        assertThat(row.getValue().status()).isEqualTo(CheckoutStatus.REJECTED);
        assertThat(row.getValue().reasons()).containsExactly(RejectionReason.store(RejectionCode.STORE_CLOSED, STORE));
        assertThat(row.getValue().causationId()).isEqualTo(cmd.eventId());
        CheckoutRejectedEvent event = payload(reply.getValue());
        assertThat(event.checkoutId()).isEqualTo(row.getValue().id().getValue());
        assertThat(event.causationId()).isEqualTo(cmd.eventId().getValue());
        assertThat(reply.getValue().aggregateId()).isEqualTo(Checkouts.CART);
        assertThat(reply.getValue().customerId()).isEqualTo(Checkouts.CUSTOMER);
        assertThat(reply.getValue().merchantId()).isNull();
        verify(transactions, never()).publish(any());
    }

    @Test
    @DisplayName("every check passes: placement with a PENDING checkout (due in 150 s) and one priced order per store")
    void placementStarted() {
        PlaceCheckoutCmd cmd = Checkouts.valid().build();
        when(checkoutRepository.findByKey(any(), eq(3L), any())).thenReturn(Optional.empty());
        when(orderQuoteClient.quote(any(), any(), anyList(), any())).thenReturn(openStore());
        when(transactions.place(any(), any())).thenReturn(PlaceResult.PLACEMENT_STARTED);

        assertThat(service.place(cmd)).isEqualTo(PlaceCheckoutOutcome.PLACEMENT_STARTED);
        ArgumentCaptor<PlacementPlan> plan = ArgumentCaptor.forClass(PlacementPlan.class);
        verify(transactions).place(plan.capture(), eq(NOW));
        assertThat(plan.getValue().checkout().status()).isEqualTo(CheckoutStatus.PENDING);
        assertThat(plan.getValue().checkout().reserveDueAt()).isEqualTo(NOW.plusSeconds(150));
        assertThat(plan.getValue().checkout().causationId()).isEqualTo(cmd.eventId());
        assertThat(plan.getValue().orders()).singleElement().satisfies(o -> {
            assertThat(o.storeCode()).isEqualTo("HCM01");
            assertThat(o.localDate()).isEqualTo(java.time.LocalDate.of(2026, 11, 16));
            assertThat(o.itemsTotal()).isEqualByComparingTo("25000");
            assertThat(o.lines()).singleElement().satisfies(l -> {
                assertThat(l.productName()).isEqualTo("Tee");
                assertThat(l.unitPrice()).isEqualByComparingTo("25000");
                assertThat(l.cartLineId()).isEqualTo(cmd.stores().get(0).lines().get(0).lineId());
            });
            assertThat(o.deliveryQuoteId()).isEqualTo(cmd.stores().get(0).quoteId());
        });
        verify(transactions, never()).storeOutcome(any(), any());
        verify(transactions, never()).publish(any());
    }

    @Test
    @DisplayName("daily cap reached: REJECTED with DAILY_CAP_REACHED for the capped store only")
    void dailyCap() {
        UUID other = UUID.fromString("00000000-0000-0000-0000-00000000b002");
        PlaceCheckoutCmd cmd = Checkouts.valid().stores(List.of(store(STORE, line("TS-M")), store(other, line("TS-M"))))
                .build();
        shown = List.of(shown.get(0), new ShownQuote(QUOTE, Checkouts.MERCHANT, other, FEE, NOW));
        when(checkoutRepository.findByKey(any(), eq(3L), any())).thenReturn(Optional.empty());
        when(orderQuoteClient.quote(any(), any(), anyList(), any())).thenReturn(openStore());
        when(transactions.place(any(), any())).thenThrow(new DailyCapReached(List.of(other)));
        when(transactions.storeOutcome(any(), any())).thenReturn(true);

        assertThat(service.place(cmd)).isEqualTo(PlaceCheckoutOutcome.REJECTED_STORED);
        ArgumentCaptor<Checkout> row = ArgumentCaptor.forClass(Checkout.class);
        verify(transactions).storeOutcome(row.capture(), any());
        assertThat(row.getValue().reasons()).containsExactly(
                RejectionReason.store(RejectionCode.DAILY_CAP_REACHED, other));
    }

    @Test
    @DisplayName("placement lost the key: re-read; a PENDING row of the same content → IN_PROGRESS, nothing sent")
    void keyTaken() {
        PlaceCheckoutCmd cmd = Checkouts.valid().build();
        Checkout pending = Checkout.pending(cmd.customerId(), cmd.cartId(), 3, ContentHash.of(cmd),
                EventId.of(UUID.randomUUID()), cmd.requestedAt(), NOW, NOW.plusSeconds(150));
        when(checkoutRepository.findByKey(any(), eq(3L), any())).thenReturn(Optional.empty())
                .thenReturn(Optional.of(pending));
        when(orderQuoteClient.quote(any(), any(), anyList(), any())).thenReturn(openStore());
        when(transactions.place(any(), any())).thenReturn(PlaceResult.KEY_TAKEN);

        assertThat(service.place(cmd)).isEqualTo(PlaceCheckoutOutcome.IN_PROGRESS);
        verify(transactions, times(1)).place(any(), any());
        verify(transactions, never()).publish(any());
        verify(transactions, never()).storeOutcome(any(), any());
    }

    @Test
    @DisplayName("a PLACED row, same content: CheckoutPlaced sent again with the new command as causation")
    void republishPlaced() {
        PlaceCheckoutCmd cmd = Checkouts.valid().build();
        Checkout placed = new Checkout(CheckoutId.newId(), cmd.customerId(), cmd.cartId(), 3, CheckoutStatus.PLACED,
                ContentHash.of(cmd), null, EventId.of(UUID.randomUUID()), cmd.requestedAt(), NOW.minusSeconds(60),
                NOW.plusSeconds(90), NOW.minusSeconds(30), NOW.minusSeconds(30));
        when(checkoutRepository.findByKey(any(), eq(3L), any())).thenReturn(Optional.of(placed));

        assertThat(service.place(cmd)).isEqualTo(PlaceCheckoutOutcome.REPUBLISHED);
        verify(transactions).republishPlaced(placed, cmd.eventId(), NOW);
        verify(transactions, never()).place(any(), any());
        verify(orderQuoteClient, never()).quote(any(), any(), anyList(), any());
    }

    @Test
    @DisplayName("a store code outside [A-Z0-9_]{1,20}, a null or negative price: stored REJECTED, place never called")
    void notSnapshottable() {
        when(checkoutRepository.findByKey(any(), eq(3L), any())).thenReturn(Optional.empty());
        when(transactions.storeOutcome(any(), any())).thenReturn(true);
        when(orderQuoteClient.quote(any(), any(), anyList(), any())).thenReturn(
                new QuoteResult.Ok(new OrderQuote("ACTIVE", "VND", true, List.of(), List.of(
                        new OrderQuote.SkuQuote("TS-M", true, PRODUCT, "ACTIVE", "ACTIVE", "VND", "Tee", "M",
                                new java.math.BigDecimal("25000"))), "q-1", "Asia/Ho_Chi_Minh",
                        java.time.LocalDate.of(2026, 11, 16), null, false, null, null, null)),
                new QuoteResult.Ok(new OrderQuote("ACTIVE", "VND", true, List.of(), List.of(
                        new OrderQuote.SkuQuote("TS-M", true, PRODUCT, "ACTIVE", "ACTIVE", "VND", "Tee", "M",
                                new java.math.BigDecimal("-1"))), "HCM01", "Asia/Ho_Chi_Minh",
                        java.time.LocalDate.of(2026, 11, 16), null, false, null, null, null)));
        assertThat(service.place(Checkouts.valid().build())).isEqualTo(PlaceCheckoutOutcome.REJECTED_STORED);
        assertThat(service.place(Checkouts.valid().cartVersion(4).build()))
                .isEqualTo(PlaceCheckoutOutcome.REJECTED_STORED);
        verify(transactions, never()).place(any(), any());
    }

    @Test
    @DisplayName("stored row, same content: its reasons sent again with its checkoutId; no quote, no insert")
    void republish() {
        PlaceCheckoutCmd cmd = Checkouts.valid().build();
        Checkout row = stored(cmd, CheckoutStatus.REJECTED, RejectionCode.STORE_CLOSED);
        when(checkoutRepository.findByKey(cmd.cartId(), 3, cmd.customerId())).thenReturn(Optional.of(row));

        assertThat(service.place(cmd)).isEqualTo(PlaceCheckoutOutcome.REPUBLISHED);

        ArgumentCaptor<OutboxMessage> reply = ArgumentCaptor.forClass(OutboxMessage.class);
        verify(transactions).publish(reply.capture());
        assertThat(payload(reply.getValue()).checkoutId()).isEqualTo(row.id().getValue());
        assertThat(payload(reply.getValue()).reasons()).extracting(CheckoutRejectedEvent.Reason::code)
                .containsExactly("STORE_CLOSED");
        assertThat(payload(reply.getValue()).causationId()).isEqualTo(cmd.eventId().getValue());
        verify(orderQuoteClient, never()).quote(any(), any(), anyList(), any());
        verify(transactions, never()).storeOutcome(any(), any());
    }

    @Test
    @DisplayName("stored row, other content: CONTENT_MISMATCH without checkoutId; no row written or changed")
    void contentMismatch() {
        PlaceCheckoutCmd first = Checkouts.valid().build();
        Checkout row = stored(first, CheckoutStatus.REJECTED, RejectionCode.STORE_CLOSED);
        PlaceCheckoutCmd other = Checkouts.valid().stores(List.of(store(STORE, line("OTHER")))).build();
        when(checkoutRepository.findByKey(other.cartId(), 3, other.customerId())).thenReturn(Optional.of(row));

        assertThat(service.place(other)).isEqualTo(PlaceCheckoutOutcome.CONTENT_MISMATCH);

        ArgumentCaptor<OutboxMessage> reply = ArgumentCaptor.forClass(OutboxMessage.class);
        verify(transactions).publish(reply.capture());
        assertThat(payload(reply.getValue()).checkoutId()).isNull();
        assertThat(payload(reply.getValue()).reasons()).extracting(CheckoutRejectedEvent.Reason::code)
                .containsExactly("CONTENT_MISMATCH");
        verify(transactions, never()).storeOutcome(any(), any());
        verify(orderQuoteClient, never()).quote(any(), any(), anyList(), any());
    }

    @Test
    @DisplayName("STALE: exactly 10 min old is not stale; 10 min + 1 s is: STALE row, no quote")
    void stale() {
        when(checkoutRepository.findByKey(any(), eq(3L), any())).thenReturn(Optional.empty());
        when(orderQuoteClient.quote(any(), any(), anyList(), any())).thenReturn(openStore());
        when(transactions.place(any(), any())).thenReturn(PlaceResult.PLACEMENT_STARTED);
        assertThat(service.place(Checkouts.valid().requestedAt(NOW.minus(Duration.ofMinutes(10))).build()))
                .isEqualTo(PlaceCheckoutOutcome.PLACEMENT_STARTED);

        when(transactions.storeOutcome(any(), any())).thenReturn(true);
        assertThat(service.place(Checkouts.valid().requestedAt(NOW.minus(Duration.ofMinutes(10)).minusSeconds(1)).build()))
                .isEqualTo(PlaceCheckoutOutcome.REJECTED_STORED);
        ArgumentCaptor<Checkout> row = ArgumentCaptor.forClass(Checkout.class);
        verify(transactions).storeOutcome(row.capture(), any());
        assertThat(row.getValue().status()).isEqualTo(CheckoutStatus.STALE);
        assertThat(row.getValue().reasons()).containsExactly(RejectionReason.checkout(RejectionCode.STALE));
        verify(orderQuoteClient, times(1)).quote(any(), any(), anyList(), any());
    }

    @Test
    @DisplayName("invalid and stale: INVALID_REQUEST wins (validated before the STALE check), no quote")
    void invalidBeforeStale() {
        when(checkoutRepository.findByKey(any(), eq(3L), any())).thenReturn(Optional.empty());
        when(transactions.storeOutcome(any(), any())).thenReturn(true);
        service.place(Checkouts.valid().requestedAt(NOW.minus(Duration.ofHours(1))).delivery(null).build());
        ArgumentCaptor<Checkout> row = ArgumentCaptor.forClass(Checkout.class);
        verify(transactions).storeOutcome(row.capture(), any());
        assertThat(row.getValue().status()).isEqualTo(CheckoutStatus.REJECTED);
        assertThat(row.getValue().reasons()).containsExactly(RejectionReason.checkout(RejectionCode.INVALID_REQUEST));
        verify(orderQuoteClient, never()).quote(any(), any(), anyList(), any());
    }

    @Test
    @DisplayName("a NUL in the address: REJECTED INVALID_REQUEST stored, no quote")
    void nulAddress() {
        when(checkoutRepository.findByKey(any(), eq(3L), any())).thenReturn(Optional.empty());
        when(transactions.storeOutcome(any(), any())).thenReturn(true);
        PlaceCheckoutCmd.Delivery nul = new PlaceCheckoutCmd.Delivery(new PlaceCheckoutCmd.Address("1 Le\u0000Loi", null,
                null, null, "Ho Chi Minh", "VN", null), "Nguyen Van A", "0901234567");
        assertThat(service.place(Checkouts.valid().delivery(nul).build()))
                .isEqualTo(PlaceCheckoutOutcome.REJECTED_STORED);
        ArgumentCaptor<Checkout> row = ArgumentCaptor.forClass(Checkout.class);
        verify(transactions).storeOutcome(row.capture(), any());
        assertThat(row.getValue().reasons()).containsExactly(RejectionReason.checkout(RejectionCode.INVALID_REQUEST));
        verify(orderQuoteClient, never()).quote(any(), any(), anyList(), any());
    }

    @Test
    @DisplayName("a key stored as INVALID_REQUEST keeps that answer even if the content would pass today (BR-ORD-05)")
    void storedAnswerWins() {
        // e.g. a 255-code-point emoji name, rejected by the old UTF-16 count and valid now
        PlaceCheckoutCmd cmd = Checkouts.valid().delivery(new PlaceCheckoutCmd.Delivery(
                Checkouts.delivery().address(), "\uD83D\uDE00".repeat(255), "0901234567")).build();
        when(checkoutRepository.findByKey(cmd.cartId(), 3, cmd.customerId()))
                .thenReturn(Optional.of(stored(cmd, CheckoutStatus.REJECTED, RejectionCode.INVALID_REQUEST)));

        assertThat(service.place(cmd)).isEqualTo(PlaceCheckoutOutcome.REPUBLISHED);
        ArgumentCaptor<OutboxMessage> reply = ArgumentCaptor.forClass(OutboxMessage.class);
        verify(transactions).publish(reply.capture());
        assertThat(payload(reply.getValue()).reasons()).extracting(CheckoutRejectedEvent.Reason::code)
                .containsExactly("INVALID_REQUEST");
        verify(orderQuoteClient, never()).quote(any(), any(), anyList(), any());
        verify(transactions, never()).storeOutcome(any(), any());
    }

    @Test
    @DisplayName("lost insert, re-read same content: the winner's outcome is sent; never a second row")
    void lostInsertSameContent() {
        PlaceCheckoutCmd cmd = Checkouts.valid().build();
        Checkout winner = stored(cmd, CheckoutStatus.REJECTED, RejectionCode.STORE_CLOSED);
        when(checkoutRepository.findByKey(cmd.cartId(), 3, cmd.customerId()))
                .thenReturn(Optional.empty()).thenReturn(Optional.of(winner));
        when(orderQuoteClient.quote(any(), any(), anyList(), any())).thenReturn(closedStore());
        when(transactions.storeOutcome(any(), any())).thenReturn(false);

        assertThat(service.place(cmd)).isEqualTo(PlaceCheckoutOutcome.REPUBLISHED);
        ArgumentCaptor<OutboxMessage> reply = ArgumentCaptor.forClass(OutboxMessage.class);
        verify(transactions).publish(reply.capture());
        assertThat(payload(reply.getValue()).checkoutId()).isEqualTo(winner.id().getValue());
        verify(transactions, times(1)).storeOutcome(any(), any());
    }

    @Test
    @DisplayName("lost insert, re-read other content → CONTENT_MISMATCH; empty re-read (another customer's key) too")
    void lostInsertMismatch() {
        PlaceCheckoutCmd cmd = Checkouts.valid().build();
        PlaceCheckoutCmd otherContent = Checkouts.valid().stores(List.of(store(STORE, line("OTHER")))).build();
        Checkout winner = stored(otherContent, CheckoutStatus.REJECTED, RejectionCode.STORE_CLOSED);
        when(checkoutRepository.findByKey(cmd.cartId(), 3, cmd.customerId()))
                .thenReturn(Optional.empty()).thenReturn(Optional.of(winner))
                .thenReturn(Optional.empty()).thenReturn(Optional.empty());
        when(orderQuoteClient.quote(any(), any(), anyList(), any())).thenReturn(closedStore());
        when(transactions.storeOutcome(any(), any())).thenReturn(false);

        assertThat(service.place(cmd)).isEqualTo(PlaceCheckoutOutcome.CONTENT_MISMATCH);
        assertThat(service.place(cmd)).isEqualTo(PlaceCheckoutOutcome.CONTENT_MISMATCH);
        ArgumentCaptor<OutboxMessage> reply = ArgumentCaptor.forClass(OutboxMessage.class);
        verify(transactions, times(2)).publish(reply.capture());
        assertThat(reply.getAllValues()).allSatisfy(m -> assertThat(payload(m).checkoutId()).isNull());
    }

    @Test
    @DisplayName("STALE lost insert: same content → republish, other content → CONTENT_MISMATCH")
    void staleLostInsert() {
        PlaceCheckoutCmd cmd = Checkouts.valid().requestedAt(NOW.minus(Duration.ofMinutes(11))).build();
        Checkout winner = stored(cmd, CheckoutStatus.STALE, RejectionCode.STALE);
        when(checkoutRepository.findByKey(cmd.cartId(), 3, cmd.customerId()))
                .thenReturn(Optional.empty()).thenReturn(Optional.of(winner));
        when(transactions.storeOutcome(any(), any())).thenReturn(false);
        assertThat(service.place(cmd)).isEqualTo(PlaceCheckoutOutcome.REPUBLISHED);
    }

    @Test
    @DisplayName("budget used up by the first store's quote: its fee is not asked and the others are not called; all STORE_UNAVAILABLE")
    void budget() {
        UUID secondStore = UUID.fromString("00000000-0000-0000-0000-00000000b002");
        PlaceCheckoutCmd cmd = Checkouts.valid().stores(List.of(store(STORE, line("TS-M")), store(secondStore,
                line("TS-M")))).build();
        when(checkoutRepository.findByKey(any(), eq(3L), any())).thenReturn(Optional.empty());
        when(orderQuoteClient.quote(any(), eq(STORE), anyList(), any())).thenAnswer(invocation -> {
            clock.advance(Duration.ofSeconds(20));
            return openStore();
        });
        when(transactions.storeOutcome(any(), any())).thenReturn(true);

        service.place(cmd);
        ArgumentCaptor<Checkout> row = ArgumentCaptor.forClass(Checkout.class);
        verify(transactions).storeOutcome(row.capture(), any());
        assertThat(row.getValue().reasons())
                .containsExactly(RejectionReason.store(RejectionCode.STORE_UNAVAILABLE, STORE),
                        RejectionReason.store(RejectionCode.STORE_UNAVAILABLE, secondStore));
        verifyNoInteractions(partner);
        verify(orderQuoteClient, never()).quote(any(), eq(secondStore), anyList(), any());
    }

    @Test
    @DisplayName("stores-service busy for 2 s: asked again every second, then placed")
    void busyThenPlaced() {
        when(checkoutRepository.findByKey(any(), eq(3L), any())).thenReturn(Optional.empty());
        when(orderQuoteClient.quote(any(), any(), anyList(), any()))
                .thenReturn(new QuoteResult.Busy(), new QuoteResult.Busy(), openStore());
        when(transactions.place(any(), any())).thenReturn(PlaceResult.PLACEMENT_STARTED);
        assertThat(service.place(Checkouts.valid().build())).isEqualTo(PlaceCheckoutOutcome.PLACEMENT_STARTED);
        verify(orderQuoteClient).quote(any(), any(), anyList(), eq(Duration.ofSeconds(20)));
        verify(orderQuoteClient).quote(any(), any(), anyList(), eq(Duration.ofSeconds(19)));
        verify(orderQuoteClient).quote(any(), any(), anyList(), eq(Duration.ofSeconds(18)));
    }

    @Test
    @DisplayName("busy for the whole budget: STORE_UNAVAILABLE; the last try had 1 s left and none came after it")
    void busyForTheWholeBudget() {
        when(checkoutRepository.findByKey(any(), eq(3L), any())).thenReturn(Optional.empty());
        when(orderQuoteClient.quote(any(), any(), anyList(), any())).thenReturn(new QuoteResult.Busy());
        when(transactions.storeOutcome(any(), any())).thenReturn(true);
        assertThat(service.place(Checkouts.valid().build())).isEqualTo(PlaceCheckoutOutcome.REJECTED_STORED);
        verify(orderQuoteClient, times(20)).quote(any(), any(), anyList(), any());
        verify(orderQuoteClient).quote(any(), any(), anyList(), eq(Duration.ofSeconds(1)));
        ArgumentCaptor<Checkout> row = ArgumentCaptor.forClass(Checkout.class);
        verify(transactions).storeOutcome(row.capture(), any());
        assertThat(row.getValue().reasons()).containsExactly(RejectionReason.store(RejectionCode.STORE_UNAVAILABLE, STORE));
    }

    @Test
    @DisplayName("another failure is not asked again; an interrupt during the wait stores nothing")
    void noRetryAndInterrupt() {
        when(checkoutRepository.findByKey(any(), eq(3L), any())).thenReturn(Optional.empty());
        when(orderQuoteClient.quote(any(), any(), anyList(), any())).thenReturn(new QuoteResult.Unavailable("HTTP 503"));
        when(transactions.storeOutcome(any(), any())).thenReturn(true);
        service.place(Checkouts.valid().build());
        verify(orderQuoteClient, times(1)).quote(any(), any(), anyList(), any());

        CheckoutProperties properties = new CheckoutProperties(null, null, null);
        PlaceCheckoutService stopping = new PlaceCheckoutService(checkoutRepository, transactions,
                new PlaceCheckoutValidator(properties), new QuoteReasonMapper(), feeCheck(), orderQuoteClient,
                new CheckoutReplyFactory(),
                new PlacementPlanner(), metrics, properties, StockSagaProperties.defaults(), clock, duration -> {
                    throw new InterruptedException();
                });
        when(orderQuoteClient.quote(any(), any(), anyList(), any())).thenReturn(new QuoteResult.Busy());
        try {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> stopping.place(Checkouts.valid().build()))
                    .isInstanceOf(IllegalStateException.class);
        } finally {
            assertThat(Thread.interrupted()).as("the interrupt is kept").isTrue();
        }
        verify(transactions, times(1)).storeOutcome(any(), any());
    }

    @Test
    @DisplayName("each call gets what is left of the budget")
    void timeLeftPassed() {
        when(checkoutRepository.findByKey(any(), eq(3L), any())).thenReturn(Optional.empty());
        when(orderQuoteClient.quote(any(), any(), anyList(), any())).thenReturn(openStore());
        service.place(Checkouts.valid().build());
        verify(orderQuoteClient).quote(any(), any(), anyList(), eq(Duration.ofSeconds(20)));
    }

    @Test
    @DisplayName("a PENDING row (placement waiting for inventory): nothing sent")
    void inProgress() {
        PlaceCheckoutCmd cmd = Checkouts.valid().build();
        Checkout pending = Checkout.pending(cmd.customerId(), cmd.cartId(), 3, ContentHash.of(cmd),
                EventId.of(UUID.randomUUID()), cmd.requestedAt(), NOW, NOW.plusSeconds(150));
        when(checkoutRepository.findByKey(any(), eq(3L), any())).thenReturn(Optional.of(pending));
        assertThat(service.place(cmd)).isEqualTo(PlaceCheckoutOutcome.IN_PROGRESS);
        verify(transactions, never()).publish(any());
        verify(transactions, never()).storeOutcome(any(), any());
    }

    @Test
    @DisplayName("a key stored as EXPIRED: any command is answered EXPIRED with its checkoutId, never CONTENT_MISMATCH")
    void expiredKey() {
        PlaceCheckoutCmd cmd = Checkouts.valid().build();
        Checkout row = Checkout.expired(cmd.customerId(), cmd.cartId(), 3, NOW.minusSeconds(60));
        when(checkoutRepository.findByKey(cmd.cartId(), 3, cmd.customerId())).thenReturn(Optional.of(row));

        assertThat(service.place(cmd)).isEqualTo(PlaceCheckoutOutcome.REPUBLISHED);

        ArgumentCaptor<OutboxMessage> reply = ArgumentCaptor.forClass(OutboxMessage.class);
        verify(transactions).publish(reply.capture());
        assertThat(payload(reply.getValue()).checkoutId()).isEqualTo(row.id().getValue());
        assertThat(payload(reply.getValue()).causationId()).isEqualTo(cmd.eventId().getValue());
        assertThat(payload(reply.getValue()).reasons()).extracting(CheckoutRejectedEvent.Reason::code)
                .containsExactly("EXPIRED");
        verify(orderQuoteClient, never()).quote(any(), any(), anyList(), any());
        verify(transactions, never()).place(any(), any());
        verify(transactions, never()).storeOutcome(any(), any());
    }

    private List<RejectionReason> rejectedWith(PlaceCheckoutCmd cmd) {
        when(checkoutRepository.findByKey(any(), eq(3L), any())).thenReturn(Optional.empty());
        when(transactions.storeOutcome(any(), any())).thenReturn(true);
        assertThat(service.place(cmd)).isEqualTo(PlaceCheckoutOutcome.REJECTED_STORED);
        ArgumentCaptor<Checkout> row = ArgumentCaptor.forClass(Checkout.class);
        ArgumentCaptor<OutboxMessage> reply = ArgumentCaptor.forClass(OutboxMessage.class);
        verify(transactions).storeOutcome(row.capture(), reply.capture());
        verify(transactions, never()).place(any(), any());
        assertThat(payload(reply.getValue()).reasons()).hasSameSizeAs(row.getValue().reasons());
        return row.getValue().reasons();
    }

    @Test
    @DisplayName("the partner is asked with the real address, the store's currency and what is left; its fee goes on the order")
    void feeOnTheOrder() {
        PlaceCheckoutCmd cmd = Checkouts.valid().build();
        when(checkoutRepository.findByKey(any(), eq(3L), any())).thenReturn(Optional.empty());
        when(orderQuoteClient.quote(any(), any(), anyList(), any())).thenAnswer(i -> {
            clock.advance(Duration.ofSeconds(4));
            return openStore();
        });
        when(transactions.place(any(), any())).thenReturn(PlaceResult.PLACEMENT_STARTED);
        assertThat(service.place(cmd)).isEqualTo(PlaceCheckoutOutcome.PLACEMENT_STARTED);
        assertThat(askedQuotes).containsExactly(QUOTE);
        verify(partner).quote(null, cmd.delivery().address(), "VND", Duration.ofSeconds(16));
        ArgumentCaptor<PlacementPlan> plan = ArgumentCaptor.forClass(PlacementPlan.class);
        verify(transactions).place(plan.capture(), any());
        assertThat(plan.getValue().orders()).singleElement().satisfies(o -> {
            assertThat(new DeliveryFee(o.deliveryFeeAmount(), o.deliveryFeeCurrency())).isEqualTo(FEE);
            assertThat(o.itemsTotal()).as("without the fee").isEqualByComparingTo("25000");
        });
    }

    @Test
    @DisplayName("another fee was shown: DELIVERY_FEE_CHANGED with the current one, next to the store's other reasons (BR-ORD-02)")
    void feeChangedWithOtherReasons() {
        shown = List.of(new ShownQuote(QUOTE, Checkouts.MERCHANT, STORE, new DeliveryFee(new BigDecimal("20000"), "VND"), NOW));
        when(orderQuoteClient.quote(any(), any(), anyList(), any())).thenReturn(closedStore());
        assertThat(rejectedWith(Checkouts.valid().build())).containsExactlyInAnyOrder(
                RejectionReason.store(RejectionCode.STORE_CLOSED, STORE), RejectionReason.feeChanged(STORE, FEE));
    }

    @Test
    @DisplayName("99 ms left for the partner: STORE_UNAVAILABLE without a call; 100 ms: it is asked")
    void noTimeForThePartner() {
        when(orderQuoteClient.quote(any(), any(), anyList(), any())).thenAnswer(i -> {
            clock.advance(Duration.ofMillis(19_901));
            return openStore();
        });
        assertThat(rejectedWith(Checkouts.valid().build()))
                .containsExactly(RejectionReason.store(RejectionCode.STORE_UNAVAILABLE, STORE));
        verifyNoInteractions(partner);

        doAnswer(i -> {
            clock.advance(Duration.ofMillis(19_900));
            return openStore();
        }).when(orderQuoteClient).quote(any(), any(), anyList(), any());
        when(transactions.place(any(), any())).thenReturn(PlaceResult.PLACEMENT_STARTED);
        assertThat(service.place(Checkouts.valid().requestedAt(clock.instant()).build()))
                .isEqualTo(PlaceCheckoutOutcome.PLACEMENT_STARTED);
        verify(partner).quote(any(), any(), any(), eq(Duration.ofMillis(100)));
    }

    @Test
    @DisplayName("a store without a usable answer: the partner is not asked, no fee reason; the refusal is counted by its code")
    void partnerNotAsked() {
        when(orderQuoteClient.quote(any(), any(), anyList(), any())).thenReturn(new QuoteResult.Unavailable("HTTP 503"));
        assertThat(rejectedWith(Checkouts.valid().build()))
                .containsExactly(RejectionReason.store(RejectionCode.STORE_UNAVAILABLE, STORE));
        verifyNoInteractions(partner);
        verify(metrics).rejected(RejectionCode.STORE_UNAVAILABLE);
        verifyNoMoreInteractions(metrics);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"XXX", "nope"})
    @DisplayName("a store without a usable currency: CURRENCY_MISMATCH, the partner is not asked and nothing is thrown")
    void noUsableCurrency(String currency) {
        when(orderQuoteClient.quote(any(), any(), anyList(), any())).thenReturn(new QuoteResult.Ok(new OrderQuote("ACTIVE",
                currency, true, List.of(), List.of(new OrderQuote.SkuQuote("TS-M", true, PRODUCT, "ACTIVE", "ACTIVE", currency,
                "Tee", "M", new BigDecimal("25000"))), "HCM01", "Asia/Ho_Chi_Minh", java.time.LocalDate.of(2026, 11, 16), null,
                false, null, null, null)));
        assertThat(rejectedWith(Checkouts.valid().build())).extracting(RejectionReason::code)
                .containsOnly(RejectionCode.CURRENCY_MISMATCH);
        verifyNoInteractions(partner);
    }

    static Stream<Arguments> malformedStores() {
        UUID other = UUID.fromString("00000000-0000-0000-0000-00000000b002");
        PlaceCheckoutCmd.Store noQuote = new PlaceCheckoutCmd.Store(Checkouts.MERCHANT, STORE, null, List.of(line("TS-M")));
        return Stream.of(
                Arguments.of("null", null, Set.of()),
                Arguments.of("empty", List.of(), Set.of()),
                Arguments.of("11 stores", IntStream.range(0, 11).mapToObj(i -> store(UUID.randomUUID(), line("TS-M")))
                        .toList(), Set.of()),
                Arguments.of("a null store", Arrays.asList(store(other, line("TS-M")), null), Set.of(QUOTE)),
                Arguments.of("no quote id", List.of(noQuote), Set.of()));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("malformedStores")
    @DisplayName("malformed stores: answered INVALID_REQUEST, never an exception, and only existing quote ids are looked up")
    void malformed(String name, List<PlaceCheckoutCmd.Store> stores, Set<UUID> ids) {
        assertThat(rejectedWith(Checkouts.valid().stores(stores).build())).extracting(RejectionReason::code)
                .containsOnly(RejectionCode.INVALID_REQUEST);
        assertThat(askedQuotes).isEqualTo(ids);
        verifyNoInteractions(partner, orderQuoteClient);
    }
}
