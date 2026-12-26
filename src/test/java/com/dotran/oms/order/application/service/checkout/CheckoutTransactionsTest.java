package com.dotran.oms.order.application.service.checkout;

import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.order.application.event.CheckoutReplyFactory;
import com.dotran.oms.order.application.event.OutboxMessage;
import com.dotran.oms.order.application.event.StockCommandFactory;
import com.dotran.oms.order.application.repository.CheckoutRepository;
import com.dotran.oms.order.application.repository.DeliveryQuoteRepository;
import com.dotran.oms.order.application.repository.DeliveryQuoteRepository.ShownQuote;
import com.dotran.oms.order.application.repository.OrderRepository;
import com.dotran.oms.order.application.repository.OutboxEventRepository;
import com.dotran.oms.order.application.repository.StoreDayCounterRepository;
import com.dotran.oms.order.application.repository.TransactionTimeoutRepository;
import com.dotran.oms.order.application.service.checkout.CheckoutTransactions.Lookup;
import com.dotran.oms.order.common.id.CartId;
import com.dotran.oms.order.domain.model.Checkout;
import com.dotran.oms.order.domain.valueobject.DeliveryFee;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("CheckoutTransactions")
class CheckoutTransactionsTest {

    @Mock private CheckoutRepository checkoutRepository;
    @Mock private OrderRepository orderRepository;
    @Mock private DeliveryQuoteRepository deliveryQuotes;
    @Mock private StoreDayCounterRepository counters;
    @Mock private OutboxEventRepository outboxEventRepository;
    @Mock private TransactionTimeoutRepository timeouts;

    @Test
    @DisplayName("storeOutcome: timeouts first, then the insert, then the reply; no reply when the insert lost")
    void storeOutcome() throws Exception {
        CheckoutTransactions tx = new CheckoutTransactions(checkoutRepository, orderRepository, deliveryQuotes, counters, outboxEventRepository, timeouts,
                new StockCommandFactory(), new CheckoutReplyFactory());
        Checkout row = mock(Checkout.class);
        OutboxMessage reply = mock(OutboxMessage.class);
        when(checkoutRepository.insertIfAbsent(row)).thenReturn(true).thenReturn(false);

        assertThat(tx.storeOutcome(row, reply)).isTrue();
        InOrder order = inOrder(timeouts, checkoutRepository, outboxEventRepository);
        order.verify(timeouts).applyLocal(Duration.ofSeconds(2), Duration.ofSeconds(3));
        order.verify(checkoutRepository).insertIfAbsent(row);
        order.verify(outboxEventRepository).saveAll(List.of(reply));

        assertThat(tx.storeOutcome(row, reply)).isFalse();
        verify(outboxEventRepository, org.mockito.Mockito.times(1)).saveAll(any());

        Transactional annotation = CheckoutTransactions.class.getMethod("storeOutcome", Checkout.class,
                OutboxMessage.class).getAnnotation(Transactional.class);
        assertThat(annotation.timeout()).isEqualTo(5);
        assertThat(CheckoutTransactions.class.getMethod("publish", OutboxMessage.class)
                .getAnnotation(Transactional.class).timeout()).isEqualTo(5);
        // The PlaceCheckout poll sizing (280 s, application.yaml) counts on these two.
        assertThat(CheckoutTransactions.class.getMethod("place",
                com.dotran.oms.order.domain.valueobject.PlacementPlan.class, java.time.Instant.class)
                .getAnnotation(Transactional.class).timeout()).isEqualTo(10);
        assertThat(CheckoutTransactions.class.getMethod("republishPlaced", Checkout.class,
                com.dotran.oms.core.domain.id.EventId.class, java.time.Instant.class)
                .getAnnotation(Transactional.class).timeout()).isEqualTo(5);
    }

    @Test
    @DisplayName("storeExpired: timeouts first, then the insert, its answer returned; nothing in the outbox; 5 s")
    void storeExpired() throws Exception {
        CheckoutTransactions tx = new CheckoutTransactions(checkoutRepository, orderRepository, deliveryQuotes, counters, outboxEventRepository, timeouts,
                new StockCommandFactory(), new CheckoutReplyFactory());
        Checkout row = mock(Checkout.class);
        when(checkoutRepository.insertIfAbsent(row)).thenReturn(true).thenReturn(false);
        assertThat(tx.storeExpired(row)).isTrue();
        InOrder order = inOrder(timeouts, checkoutRepository);
        order.verify(timeouts).applyLocal(Duration.ofSeconds(2), Duration.ofSeconds(3));
        order.verify(checkoutRepository).insertIfAbsent(row);
        assertThat(tx.storeExpired(row)).isFalse();
        org.mockito.Mockito.verifyNoInteractions(outboxEventRepository);
        assertThat(CheckoutTransactions.class.getMethod("storeExpired", Checkout.class)
                .getAnnotation(Transactional.class).timeout()).isEqualTo(5);
    }

    @Test
    @DisplayName("publish: timeouts, then the reply; no checkout write")
    void publish() {
        CheckoutTransactions tx = new CheckoutTransactions(checkoutRepository, orderRepository, deliveryQuotes, counters, outboxEventRepository, timeouts,
                new StockCommandFactory(), new CheckoutReplyFactory());
        OutboxMessage reply = mock(OutboxMessage.class);
        tx.publish(reply);
        verify(outboxEventRepository).saveAll(List.of(reply));
        verify(checkoutRepository, never()).insertIfAbsent(any());
    }

    @Test
    @DisplayName("lookup: read-only, at most 5 s, timeouts first, the quotes scoped by the customer")
    void lookup() throws Exception {
        CheckoutTransactions tx = new CheckoutTransactions(checkoutRepository, orderRepository, deliveryQuotes, counters,
                outboxEventRepository, timeouts, new StockCommandFactory(), new CheckoutReplyFactory());
        CartId cart = CartId.of(UUID.randomUUID());
        CustomerId customer = CustomerId.of(UUID.randomUUID());
        Set<UUID> ids = Set.of(UUID.randomUUID());
        Checkout row = mock(Checkout.class);
        ShownQuote quote = new ShownQuote(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                new DeliveryFee(BigDecimal.ONE, "VND"), Instant.EPOCH);
        when(checkoutRepository.findByKey(cart, 3, customer)).thenReturn(Optional.empty(), Optional.of(row));
        when(deliveryQuotes.findShown(customer, ids)).thenReturn(List.of(quote));

        assertThat(tx.lookup(cart, 3, customer, ids)).isEqualTo(new Lookup(Optional.empty(), List.of(quote)));
        assertThat(tx.lookup(cart, 3, customer, ids)).as("a stored key is answered without its quotes")
                .isEqualTo(new Lookup(Optional.of(row), List.of()));
        verify(deliveryQuotes, org.mockito.Mockito.times(1)).findShown(any(), any());
        InOrder order = inOrder(timeouts, checkoutRepository, deliveryQuotes);
        order.verify(timeouts).applyLocal(any(), any());
        order.verify(checkoutRepository).findByKey(cart, 3, customer);
        order.verify(deliveryQuotes).findShown(customer, ids);

        Transactional annotation = CheckoutTransactions.class.getMethod("lookup", CartId.class, long.class,
                CustomerId.class, Set.class).getAnnotation(Transactional.class);
        assertThat(annotation.readOnly()).isTrue();
        assertThat(annotation.timeout()).isEqualTo(5);
    }
}
