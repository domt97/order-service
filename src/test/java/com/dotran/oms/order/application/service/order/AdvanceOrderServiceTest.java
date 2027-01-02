package com.dotran.oms.order.application.service.order;

import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.exception.NotFoundException;
import com.dotran.oms.order.application.repository.OrderRepository;
import com.dotran.oms.order.application.repository.OrderTransition;
import com.dotran.oms.order.application.repository.StoreOrderViewRepository;
import com.dotran.oms.order.application.repository.TransactionTimeoutRepository;
import com.dotran.oms.order.application.service.access.StoreAccessGuard;
import com.dotran.oms.order.domain.enums.OrderStatus;
import com.dotran.oms.order.domain.enums.PreparationStep;
import com.dotran.oms.order.domain.enums.StockState;
import com.dotran.oms.order.domain.exception.StoreDecisionException;
import com.dotran.oms.order.domain.model.Order;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.ZoneOffset;
import java.util.Optional;

import static com.dotran.oms.order.application.service.order.StoreOrderFixtures.NOW;
import static com.dotran.oms.order.application.service.order.StoreOrderFixtures.awaiting;
import static com.dotran.oms.order.application.service.order.StoreOrderFixtures.ref;
import static com.dotran.oms.order.application.service.order.StoreOrderFixtures.seen;
import static com.dotran.oms.order.application.service.order.StoreOrderFixtures.view;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class AdvanceOrderServiceTest {

    private static final UserId ACTOR = UserId.of("kc-hoa");

    private final OrderRepository orders = mock(OrderRepository.class);
    private final StoreOrderViewRepository views = mock(StoreOrderViewRepository.class);
    private final StoreAccessGuard guard = mock(StoreAccessGuard.class);
    private final AdvanceOrderService service = new AdvanceOrderService(orders, views, mock(TransactionTimeoutRepository.class),
            guard, Clock.fixed(NOW, ZoneOffset.UTC));

    private Order given(Order o) {
        when(orders.lockVisible(o.id(), o.merchantId(), o.storeId())).thenReturn(Optional.of(o));
        when(views.find(ref(o))).thenReturn(Optional.of(view(o)));
        return o;
    }

    @BeforeEach
    void defaults() {
        when(orders.transition(any())).thenReturn(true);
    }

    private OrderTransition written() {
        ArgumentCaptor<OrderTransition> t = ArgumentCaptor.forClass(OrderTransition.class);
        verify(orders).transition(t.capture());
        return t.getValue();
    }

    @Test
    @DisplayName("preparing: ACCEPTED → PREPARING by the store's user, the stock untouched, only its own time")
    void prepares() {
        Order o = given(seen(OrderStatus.ACCEPTED, StockState.CONFIRMED, null, null));
        service.advance(ref(o), PreparationStep.PREPARING, ACTOR);

        OrderTransition t = written();
        assertThat(t.fromStatus()).isEqualTo(OrderStatus.ACCEPTED);
        assertThat(t.toStatus()).isEqualTo(OrderStatus.PREPARING);
        assertThat(t.fromStock()).isEqualTo(StockState.CONFIRMED);
        assertThat(t.toStock()).isEqualTo(StockState.CONFIRMED);
        assertThat(t.storeId()).isEqualTo(o.storeId());
        assertThat(t.preparingAt()).isEqualTo(NOW);
        assertThat(t.readyAt()).isNull();
        assertThat(t.actor()).isEqualTo("STORE");
        assertThat(t.reason()).isEqualTo("STORE_PREPARING");
        assertThat(t.actorUserId()).isEqualTo(ACTOR);
        verify(guard).require(ACTOR, o.merchantId(), o.storeId());
    }

    @Test
    @DisplayName("ready straight from ACCEPTED: no preparing time is made up")
    void readyAtOnce() {
        Order o = given(seen(OrderStatus.ACCEPTED, StockState.CONFIRMED, null, null));
        service.advance(ref(o), PreparationStep.READY, ACTOR);

        OrderTransition t = written();
        assertThat(t.fromStatus()).isEqualTo(OrderStatus.ACCEPTED);
        assertThat(t.toStatus()).isEqualTo(OrderStatus.READY);
        assertThat(t.preparingAt()).isNull();
        assertThat(t.readyAt()).isEqualTo(NOW);
        assertThat(t.reason()).isEqualTo("STORE_READY");
    }

    @Test
    @DisplayName("a step behind the order: answered, nothing written; an order that still waits: refused, nothing written")
    void nothingWritten() {
        Order ready = given(seen(OrderStatus.READY, StockState.CONFIRMED, null, null));
        assertThat(service.advance(ref(ready), PreparationStep.PREPARING, ACTOR).id()).isEqualTo(ready.id().getValue());
        Order waiting = given(awaiting());
        assertThatThrownBy(() -> service.advance(ref(waiting), PreparationStep.READY, ACTOR))
                .isInstanceOf(StoreDecisionException.class).extracting("code").isEqualTo("ORDER_NOT_ACCEPTED");
        verify(orders, never()).transition(any());
    }

    @Test
    @DisplayName("no access: the guard's 404 before any lock; a null caller is refused before anything")
    void noAccess() {
        Order o = given(seen(OrderStatus.ACCEPTED, StockState.CONFIRMED, null, null));
        assertThatThrownBy(() -> service.advance(ref(o), PreparationStep.READY, null)).isInstanceOf(NullPointerException.class);
        verifyNoInteractions(guard);
        doThrow(new NotFoundException(StoreOrderQueryService.NOT_FOUND)).when(guard).require(ACTOR, o.merchantId(), o.storeId());
        assertThatThrownBy(() -> service.advance(ref(o), PreparationStep.READY, ACTOR)).isInstanceOf(NotFoundException.class);
        verify(orders, never()).lockVisible(any(), any(), any());
    }

    @Test
    @DisplayName("the guarded update misses a locked order: an error, never a success")
    void missed() {
        Order o = given(seen(OrderStatus.ACCEPTED, StockState.CONFIRMED, null, null));
        when(orders.transition(any())).thenReturn(false);
        assertThatThrownBy(() -> service.advance(ref(o), PreparationStep.READY, ACTOR)).isInstanceOf(IllegalStateException.class);
    }
}
