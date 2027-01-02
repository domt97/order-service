package com.dotran.oms.order.application.service.order;

import com.dotran.oms.order.application.service.access.StoreAccessGuard;
import com.dotran.oms.order.application.service.delivery.DeliveryBookings;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.exception.NotFoundException;
import com.dotran.oms.order.application.metrics.SagaMetrics;
import com.dotran.oms.order.application.repository.OrderRepository;
import com.dotran.oms.order.application.repository.OrderTransition;
import com.dotran.oms.order.application.repository.StoreOrderViewRepository;
import com.dotran.oms.order.application.repository.TransactionTimeoutRepository;
import com.dotran.oms.order.domain.enums.OrderStatus;
import com.dotran.oms.order.domain.enums.StockState;
import com.dotran.oms.order.domain.enums.StoreRejectReason;
import com.dotran.oms.order.domain.exception.StoreDecisionException;
import com.dotran.oms.order.domain.model.Order;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.ZoneOffset;
import java.util.Optional;

import static com.dotran.oms.order.application.service.order.StoreOrderFixtures.DUE;
import static com.dotran.oms.order.application.service.order.StoreOrderFixtures.NOW;
import static com.dotran.oms.order.application.service.order.StoreOrderFixtures.awaiting;
import static com.dotran.oms.order.application.service.order.StoreOrderFixtures.ref;
import static com.dotran.oms.order.application.service.order.StoreOrderFixtures.seen;
import static com.dotran.oms.order.application.service.order.StoreOrderFixtures.view;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AcceptOrderServiceTest {

    private final OrderRepository orders = mock(OrderRepository.class);
    private final StoreOrderViewRepository views = mock(StoreOrderViewRepository.class);
    private final SagaMetrics metrics = mock(SagaMetrics.class);
    private final DeliveryBookings bookings = mock(DeliveryBookings.class);
    private final StoreAccessGuard guard = mock(StoreAccessGuard.class);
    private static final UserId ACTOR = UserId.of("kc-hoa");
    private Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);

    private AcceptOrderService service() {
        return new AcceptOrderService(orders, views, mock(TransactionTimeoutRepository.class), metrics, bookings, guard,
                clock);
    }

    private Order given(Order o) {
        when(orders.lockVisible(o.id(), o.merchantId(), o.storeId())).thenReturn(Optional.of(o));
        when(views.find(ref(o))).thenReturn(Optional.of(view(o)));
        return o;
    }

    @BeforeEach
    void defaults() {
        when(orders.transition(any())).thenReturn(true);
    }

    @Test
    @DisplayName("before the deadline: ACCEPTED/CONFIRMED guarded by store and accept_due_at > now; ready = now + 15 min; no counter, no message")
    void accepts() {
        Order o = given(awaiting());
        assertThat(service().accept(ref(o), ACTOR).id()).isEqualTo(o.id().getValue());

        verify(bookings).accepted(o, NOW);
        ArgumentCaptor<OrderTransition> t = ArgumentCaptor.forClass(OrderTransition.class);
        verify(orders).transition(t.capture());
        assertThat(t.getValue().fromStatus()).isEqualTo(OrderStatus.PLACED);
        assertThat(t.getValue().fromStock()).isEqualTo(StockState.CONFIRMED);
        assertThat(t.getValue().toStatus()).isEqualTo(OrderStatus.ACCEPTED);
        assertThat(t.getValue().toStock()).isEqualTo(StockState.CONFIRMED);
        assertThat(t.getValue().storeId()).isEqualTo(o.storeId());
        assertThat(t.getValue().dueAfter()).isEqualTo(NOW);
        assertThat(t.getValue().acceptedAt()).isEqualTo(NOW);
        assertThat(t.getValue().decidedAt()).isEqualTo(NOW);
        assertThat(t.getValue().promisedReadyAt()).isEqualTo(NOW.plusSeconds(900));
        assertThat(t.getValue().actor()).isEqualTo("STORE");
        assertThat(t.getValue().reason()).isEqualTo("STORE_ACCEPT");
        assertThat(t.getValue().releaseReason()).isNull();
        assertThat(t.getValue().actorUserId()).isEqualTo(ACTOR);
        verify(metrics).accepted("STORE");
        verify(guard).require(ACTOR, o.merchantId(), o.storeId());
    }

    @Test
    @DisplayName("the caller may not act for the store: the guard's 404 before any order lock; nothing written")
    void noAccess() {
        Order o = given(awaiting());
        org.mockito.Mockito.doThrow(new NotFoundException(StoreOrderQueryService.NOT_FOUND)).when(guard)
                .require(ACTOR, o.merchantId(), o.storeId());
        assertThatThrownBy(() -> service().accept(ref(o), ACTOR)).isInstanceOf(NotFoundException.class)
                .hasMessage(StoreOrderQueryService.NOT_FOUND);
        verify(orders, never()).lockVisible(any(), any(), any());
        verify(orders, never()).transition(any());
        verify(metrics, never()).accepted(any());
    }

    @Test
    @DisplayName("a null caller is refused before anything (Q6)")
    void nullActor() {
        Order o = given(awaiting());
        assertThatThrownBy(() -> service().accept(ref(o), null)).isInstanceOf(NullPointerException.class);
        org.mockito.Mockito.verifyNoInteractions(guard);
        verify(orders, never()).lockVisible(any(), any(), any());
    }

    @Test
    @DisplayName("an accepted order accepted again: 200, nothing written")
    void repeat() {
        Order o = given(seen(OrderStatus.ACCEPTED, StockState.CONFIRMED, null, null));
        service().accept(ref(o), ACTOR);
        verify(orders, never()).transition(any());
        verify(metrics, never()).accepted(any());
    }

    @Test
    @DisplayName("refusals: at the deadline or after a timeout ACCEPT_WINDOW_CLOSED; staff-rejected ORDER_REJECTED; nothing written")
    void refusals() {
        clock = Clock.fixed(DUE, ZoneOffset.UTC);
        Order atDeadline = given(awaiting());
        assertThatThrownBy(() -> service().accept(ref(atDeadline), ACTOR)).isInstanceOf(StoreDecisionException.class)
                .extracting("code").isEqualTo("ACCEPT_WINDOW_CLOSED");
        clock = Clock.fixed(NOW, ZoneOffset.UTC);
        Order timedOut = given(seen(OrderStatus.REJECTED, StockState.RELEASE_SENT, StoreRejectReason.ACCEPT_TIMEOUT,
                null));
        assertThatThrownBy(() -> service().accept(ref(timedOut), ACTOR)).extracting("code")
                .isEqualTo("ACCEPT_WINDOW_CLOSED");
        Order byStaff = given(seen(OrderStatus.REJECTED, StockState.RELEASED, StoreRejectReason.TOO_BUSY, null));
        assertThatThrownBy(() -> service().accept(ref(byStaff), ACTOR)).extracting("code").isEqualTo("ORDER_REJECTED");
        Order cancelled = given(seen(OrderStatus.CANCELLED, StockState.RELEASE_SENT, null, null));
        assertThatThrownBy(() -> service().accept(ref(cancelled), ACTOR)).extracting("code")
                .isEqualTo("ORDER_NOT_ACCEPTABLE");
        verify(orders, never()).transition(any());
        verify(metrics, never()).accepted(any());
    }

    @Test
    @DisplayName("not visible (missing, another merchant or store, not confirmed): 404, nothing written")
    void notVisible() {
        Order o = awaiting();
        when(orders.lockVisible(any(), any(), any())).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service().accept(ref(o), ACTOR)).isInstanceOf(NotFoundException.class)
                .hasMessage("Order not found");
        verify(orders, never()).transition(any());
    }

    @Test
    @DisplayName("the guarded update misses on the locked row: an invariant breach, IllegalStateException (500, rolled back)")
    void missOnLockedRow() {
        Order o = given(awaiting());
        when(orders.transition(any())).thenReturn(false);
        assertThatThrownBy(() -> service().accept(ref(o), ACTOR)).isInstanceOf(IllegalStateException.class);
        verify(metrics, never()).accepted(any());
    }
}
