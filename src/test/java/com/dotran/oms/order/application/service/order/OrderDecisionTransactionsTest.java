package com.dotran.oms.order.application.service.order;

import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.order.application.config.StockSagaProperties;
import com.dotran.oms.order.application.event.OutboxMessage;
import com.dotran.oms.order.application.event.StockCommandFactory;
import com.dotran.oms.order.application.metrics.SagaMetrics;
import com.dotran.oms.order.application.repository.OrderRepository;
import com.dotran.oms.order.application.repository.OrderTransition;
import com.dotran.oms.order.application.repository.OutboxEventRepository;
import com.dotran.oms.order.application.repository.StoreDayCounterRepository;
import com.dotran.oms.order.application.repository.TransactionTimeoutRepository;
import com.dotran.oms.order.domain.enums.OrderStatus;
import com.dotran.oms.order.domain.enums.StockState;
import com.dotran.oms.order.domain.enums.StoreRejectReason;
import com.dotran.oms.order.domain.model.Order;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static com.dotran.oms.order.application.service.order.StoreOrderFixtures.NOW;
import static com.dotran.oms.order.application.service.order.StoreOrderFixtures.awaiting;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class OrderDecisionTransactionsTest {

    private final OrderRepository orders = mock(OrderRepository.class);
    private final StoreDayCounterRepository counters = mock(StoreDayCounterRepository.class);
    private final OutboxEventRepository outbox = mock(OutboxEventRepository.class);
    private final SagaMetrics metrics = mock(SagaMetrics.class);
    private final OrderDecisionTransactions decisions = new OrderDecisionTransactions(orders, counters, outbox,
            new StockCommandFactory(), StockSagaProperties.defaults(), metrics,
            mock(TransactionTimeoutRepository.class), Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    @DisplayName("reject: REJECTED/RELEASE_SENT (due now + 150 s, restock, release reason, code, decided), slot back, one Release")
    @SuppressWarnings("unchecked")
    void reject() {
        Order o = awaiting();
        when(orders.transition(any())).thenReturn(true);
        when(counters.giveBack(o.storeId(), o.localDate(), o.merchantId())).thenReturn(true);

        decisions.reject(o, "STORE", UserId.of("kc-hoa"), StoreRejectReason.OUT_OF_STOCK, "STORE_REJECTED", NOW);

        ArgumentCaptor<OrderTransition> t = ArgumentCaptor.forClass(OrderTransition.class);
        verify(orders).transition(t.capture());
        OrderTransition v = t.getValue();
        assertThat(List.of(v.fromStatus(), v.toStatus())).containsExactly(OrderStatus.PLACED, OrderStatus.REJECTED);
        assertThat(List.of(v.fromStock(), v.toStock())).containsExactly(StockState.CONFIRMED, StockState.RELEASE_SENT);
        assertThat(v.storeId()).isEqualTo(o.storeId());
        assertThat(v.dueAfter()).isNull(); // a reject is not guarded by the deadline
        assertThat(v.stockDueAt()).isEqualTo(NOW.plusSeconds(150));
        assertThat(v.releaseRestock()).isTrue();
        assertThat(v.releaseReason()).isEqualTo("STORE_REJECTED");
        assertThat(v.rejectReason()).isEqualTo(StoreRejectReason.OUT_OF_STOCK);
        assertThat(v.decidedAt()).isEqualTo(NOW);
        assertThat(v.actor()).isEqualTo("STORE");
        assertThat(v.reason()).isEqualTo("OUT_OF_STOCK");
        assertThat(v.actorUserId()).isEqualTo(UserId.of("kc-hoa"));
        ArgumentCaptor<List<OutboxMessage>> sent = ArgumentCaptor.forClass(List.class);
        verify(outbox).saveAll(sent.capture());
        assertThat(sent.getValue()).singleElement().satisfies(m ->
                assertThat(m.eventType()).isEqualTo("ReleaseStockReservation"));
        verify(metrics).storeRejected("STORE", StoreRejectReason.OUT_OF_STOCK);
        verify(metrics, never()).counterGiveBackMissed();
    }

    @Test
    @DisplayName("a slot that cannot be given back: ERROR + metric, the reject still goes through")
    void giveBackMissed() {
        Order o = awaiting();
        when(orders.transition(any())).thenReturn(true);
        decisions.reject(o, "SYSTEM", null, StoreRejectReason.ACCEPT_TIMEOUT, "ACCEPT_TIMEOUT", NOW);
        verify(metrics).counterGiveBackMissed();
        verify(outbox).saveAll(any());
    }

    @Test
    @DisplayName("the guarded update misses on the locked row: throws before the slot or the Release")
    void miss() {
        when(orders.transition(any())).thenReturn(false);
        assertThatThrownBy(() -> decisions.reject(awaiting(), "STORE", UserId.of("kc-hoa"), StoreRejectReason.OTHER,
                "STORE_REJECTED", NOW))
                .isInstanceOf(IllegalStateException.class);
        verifyNoInteractions(counters, outbox);
    }

    @Test
    @DisplayName("Q6: a STORE reject without its user, or a SYSTEM reject with one → IllegalArgumentException, nothing written")
    void actorUserRequiredForStoreOnly() {
        assertThatThrownBy(() -> decisions.reject(awaiting(), "STORE", null, StoreRejectReason.OTHER, "STORE_REJECTED",
                NOW)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> decisions.reject(awaiting(), "SYSTEM", UserId.of("kc-hoa"),
                StoreRejectReason.ACCEPT_TIMEOUT, "ACCEPT_TIMEOUT", NOW)).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(orders, counters, outbox);
    }

    @Test
    @DisplayName("job step: the locked overdue order rejected by SYSTEM for ACCEPT_TIMEOUT; none due → false, nothing written")
    void rejectOneOverdue() {
        Order o = awaiting();
        when(orders.lockNextOverdue(NOW, Set.of())).thenReturn(Optional.of(o), Optional.empty());
        when(orders.transition(any())).thenReturn(true);
        when(counters.giveBack(o.storeId(), o.localDate(), o.merchantId())).thenReturn(true);

        assertThat(decisions.rejectOneOverdue(Set.of())).isTrue();
        ArgumentCaptor<OrderTransition> t = ArgumentCaptor.forClass(OrderTransition.class);
        verify(orders).transition(t.capture());
        assertThat(t.getValue().actor()).isEqualTo("SYSTEM");
        assertThat(t.getValue().rejectReason()).isEqualTo(StoreRejectReason.ACCEPT_TIMEOUT);
        assertThat(t.getValue().releaseReason()).isEqualTo("ACCEPT_TIMEOUT");
        assertThat(t.getValue().endedAt()).isEqualTo(NOW);
        assertThat(t.getValue().storeId()).isEqualTo(o.storeId());
        verify(metrics).storeRejected("SYSTEM", StoreRejectReason.ACCEPT_TIMEOUT);

        assertThat(decisions.rejectOneOverdue(Set.of())).isFalse();
        verify(outbox).saveAll(any()); // once, for the first call only
    }

    @Test
    @DisplayName("job step failing after the lock: OverdueRejectFailure naming the order, the cause kept")
    void rejectOneOverdueFailure() {
        Order o = awaiting();
        when(orders.lockNextOverdue(any(), any())).thenReturn(Optional.of(o));
        IllegalStateException cause = new IllegalStateException("boom");
        when(orders.transition(any())).thenThrow(cause);
        assertThatThrownBy(() -> decisions.rejectOneOverdue(Set.of())).isInstanceOf(OverdueRejectFailure.class)
                .hasCause(cause).satisfies(e -> {
                    assertThat(((OverdueRejectFailure) e).orderId()).isEqualTo(o.id());
                    assertThat(((OverdueRejectFailure) e).merchantId()).isEqualTo(o.merchantId());
                });
    }

    @Test
    @DisplayName("cancel, stock confirmed: CANCELLED/RELEASE_SENT by CUSTOMER with time and reason, no decision, slot back, one Release")
    @SuppressWarnings("unchecked")
    void cancelConfirmed() {
        Order o = awaiting();
        when(orders.transition(any())).thenReturn(true);
        when(counters.giveBack(o.storeId(), o.localDate(), o.merchantId())).thenReturn(true);

        decisions.cancel(o, NOW);

        ArgumentCaptor<OrderTransition> t = ArgumentCaptor.forClass(OrderTransition.class);
        verify(orders).transition(t.capture());
        OrderTransition v = t.getValue();
        assertThat(List.of(v.fromStatus(), v.toStatus())).containsExactly(OrderStatus.PLACED, OrderStatus.CANCELLED);
        assertThat(List.of(v.fromStock(), v.toStock())).containsExactly(StockState.CONFIRMED, StockState.RELEASE_SENT);
        assertThat(v.stockDueAt()).isEqualTo(NOW.plusSeconds(150));
        assertThat(v.releaseRestock()).isTrue();
        assertThat(v.releaseReason()).isEqualTo("CUSTOMER_CANCELLED");
        assertThat(v.cancelledAt()).isEqualTo(NOW);
        assertThat(v.endedAt()).isEqualTo(NOW);
        assertThat(v.cancelReason().name()).isEqualTo("CUSTOMER_CANCELLED");
        assertThat(v.decidedAt()).isNull();
        assertThat(v.actor()).isEqualTo("CUSTOMER");
        assertThat(v.actorUserId()).isNull();
        ArgumentCaptor<List<OutboxMessage>> sent = ArgumentCaptor.forClass(List.class);
        verify(outbox).saveAll(sent.capture());
        assertThat(sent.getValue()).singleElement().satisfies(m ->
                assertThat(m.eventType()).isEqualTo("ReleaseStockReservation"));
        verify(metrics).customerCancelled(StockState.CONFIRMED);
        verify(metrics, never()).counterGiveBackMissed();
    }

    @Test
    @DisplayName("cancel, stock not answered: CANCELLED, still CONFIRM_SENT with its due time, slot back, nothing sent")
    void cancelUnanswered() {
        Order o = StoreOrderFixtures.seen(OrderStatus.PLACED, StockState.CONFIRM_SENT, null, null);
        when(orders.transition(any())).thenReturn(true);
        when(counters.giveBack(o.storeId(), o.localDate(), o.merchantId())).thenReturn(true);

        decisions.cancel(o, NOW);

        ArgumentCaptor<OrderTransition> t = ArgumentCaptor.forClass(OrderTransition.class);
        verify(orders).transition(t.capture());
        assertThat(List.of(t.getValue().fromStock(), t.getValue().toStock())).containsOnly(StockState.CONFIRM_SENT);
        assertThat(t.getValue().releaseReason()).isNull();
        assertThat(t.getValue().endedAt()).as("the store never saw it").isNull();
        verify(counters).giveBack(o.storeId(), o.localDate(), o.merchantId());
        verifyNoInteractions(outbox);
        verify(metrics).customerCancelled(StockState.CONFIRM_SENT);
    }

    @Test
    @DisplayName("cancel: the guarded update misses on the locked row: throws before the slot or the Release")
    void cancelMiss() {
        when(orders.transition(any())).thenReturn(false);
        assertThatThrownBy(() -> decisions.cancel(awaiting(), NOW)).isInstanceOf(IllegalStateException.class);
        verifyNoInteractions(counters, outbox);
    }
}
