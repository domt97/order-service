package com.dotran.oms.order.application.service.order;

import com.dotran.oms.order.application.service.access.StoreAccessGuard;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.exception.NotFoundException;
import com.dotran.oms.core.exception.ValidationException;
import com.dotran.oms.order.application.repository.OrderRepository;
import com.dotran.oms.order.application.repository.StoreOrderViewRepository;
import com.dotran.oms.order.application.repository.TransactionTimeoutRepository;
import com.dotran.oms.order.domain.enums.OrderStatus;
import com.dotran.oms.order.domain.enums.StockState;
import com.dotran.oms.order.domain.enums.StoreRejectReason;
import com.dotran.oms.order.domain.exception.StoreDecisionException;
import com.dotran.oms.order.domain.model.Order;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Clock;
import java.time.ZoneOffset;
import java.util.Optional;

import static com.dotran.oms.order.application.service.order.StoreOrderFixtures.DUE;
import static com.dotran.oms.order.application.service.order.StoreOrderFixtures.NOW;
import static com.dotran.oms.order.application.service.order.StoreOrderFixtures.awaiting;
import static com.dotran.oms.order.application.service.order.StoreOrderFixtures.ref;
import static com.dotran.oms.order.application.service.order.StoreOrderFixtures.seen;
import static com.dotran.oms.order.application.service.order.StoreOrderFixtures.view;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class RejectOrderServiceTest {

    private final OrderRepository orders = mock(OrderRepository.class);
    private final StoreOrderViewRepository views = mock(StoreOrderViewRepository.class);
    private final OrderDecisionTransactions decisions = mock(OrderDecisionTransactions.class);
    private final StoreAccessGuard guard = mock(StoreAccessGuard.class);
    private static final UserId ACTOR = UserId.of("kc-hoa");
    private Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);

    private RejectOrderService service() {
        return new RejectOrderService(orders, views, mock(TransactionTimeoutRepository.class), decisions, guard, clock);
    }

    private Order given(Order o) {
        when(orders.lockVisible(o.id(), o.merchantId(), o.storeId())).thenReturn(Optional.of(o));
        when(views.find(ref(o))).thenReturn(Optional.of(view(o)));
        return o;
    }

    @Test
    @DisplayName("a waiting order: the shared reject with actor STORE, the staff code and release reason STORE_REJECTED")
    void rejects() {
        Order o = given(awaiting());
        service().reject(ref(o), "TOO_BUSY", ACTOR);
        verify(decisions).reject(o, "STORE", ACTOR, StoreRejectReason.TOO_BUSY, "STORE_REJECTED", NOW);
    }

    @Test
    @DisplayName("after the deadline, before the job: still rejected by staff with their code")
    void afterDeadline() {
        clock = Clock.fixed(DUE.plusSeconds(5), ZoneOffset.UTC);
        Order o = given(awaiting());
        service().reject(ref(o), "OUT_OF_STOCK", ACTOR);
        verify(decisions).reject(o, "STORE", ACTOR, StoreRejectReason.OUT_OF_STOCK, "STORE_REJECTED", DUE.plusSeconds(5));
    }

    @Test
    @DisplayName("a staff-rejected order rejected again (any code): 200, nothing written, the first code stays")
    void repeat() {
        Order o = given(seen(OrderStatus.REJECTED, StockState.RELEASE_SENT, StoreRejectReason.TOO_BUSY, null));
        service().reject(ref(o), "OTHER", ACTOR);
        verifyNoInteractions(decisions);
    }

    @Test
    @DisplayName("refusals: accepted ORDER_ACCEPTED; rejected for the deadline ACCEPT_WINDOW_CLOSED; cancelled ORDER_NOT_REJECTABLE")
    void refusals() {
        Order accepted = given(seen(OrderStatus.ACCEPTED, StockState.CONFIRMED, null, null));
        assertThatThrownBy(() -> service().reject(ref(accepted), "OTHER", ACTOR)).isInstanceOf(StoreDecisionException.class)
                .extracting("code").isEqualTo("ORDER_ACCEPTED");
        Order timedOut = given(seen(OrderStatus.REJECTED, StockState.RELEASED, StoreRejectReason.ACCEPT_TIMEOUT,
                null));
        assertThatThrownBy(() -> service().reject(ref(timedOut), "OTHER", ACTOR)).extracting("code")
                .isEqualTo("ACCEPT_WINDOW_CLOSED");
        Order cancelled = given(seen(OrderStatus.CANCELLED, StockState.RELEASE_SENT, null, null));
        assertThatThrownBy(() -> service().reject(ref(cancelled), "OTHER", ACTOR)).extracting("code")
                .isEqualTo("ORDER_NOT_REJECTABLE");
        verifyNoInteractions(decisions);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "ACCEPT_TIMEOUT", "too_busy", "NOPE"})
    @DisplayName("a missing, unknown or system-only code: 400 before any lock, without the input in the message")
    void badReason(String code) {
        Order o = given(awaiting());
        assertThatThrownBy(() -> service().reject(ref(o), code, ACTOR)).isInstanceOf(ValidationException.class)
                .hasMessage(RejectOrderService.BAD_REASON);
        verify(orders, never()).lockVisible(any(), any(), any());
        verifyNoInteractions(decisions);
    }

    @Test
    @DisplayName("the caller may not act for the store: the guard's 404 after the code check, before any order lock; nothing written")
    void noAccess() {
        Order o = given(awaiting());
        org.mockito.Mockito.doThrow(new NotFoundException(StoreOrderQueryService.NOT_FOUND)).when(guard)
                .require(ACTOR, o.merchantId(), o.storeId());
        assertThatThrownBy(() -> service().reject(ref(o), "OTHER", ACTOR)).isInstanceOf(NotFoundException.class)
                .hasMessage(StoreOrderQueryService.NOT_FOUND);
        verify(orders, never()).lockVisible(any(), any(), any());
        verifyNoInteractions(decisions);
    }

    @Test
    @DisplayName("a bad code is 400 before the guard; a null caller is refused before anything")
    void orderOfChecks() {
        Order o = given(awaiting());
        assertThatThrownBy(() -> service().reject(ref(o), "NOPE", ACTOR)).isInstanceOf(ValidationException.class);
        verifyNoInteractions(guard);
        assertThatThrownBy(() -> service().reject(ref(o), "OTHER", null)).isInstanceOf(NullPointerException.class);
        verifyNoInteractions(guard, decisions);
        verify(orders, never()).lockVisible(any(), any(), any());
    }

    @Test
    @DisplayName("not visible: 404, nothing written")
    void notVisible() {
        when(orders.lockVisible(any(), any(), any())).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service().reject(ref(awaiting()), "OTHER", ACTOR)).isInstanceOf(NotFoundException.class);
        verifyNoInteractions(decisions);
    }
}
