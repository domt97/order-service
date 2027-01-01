package com.dotran.oms.order.application.service.order;

import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.core.exception.NotFoundException;
import com.dotran.oms.order.application.command.order.CancelOrderCmd;
import com.dotran.oms.order.application.dto.order.CustomerOrderView;
import com.dotran.oms.order.application.repository.CustomerOrderViewRepository;
import com.dotran.oms.order.application.repository.OrderRepository;
import com.dotran.oms.order.application.repository.TransactionTimeoutRepository;
import com.dotran.oms.order.domain.enums.OrderStatus;
import com.dotran.oms.order.domain.enums.StockState;
import com.dotran.oms.order.domain.enums.StoreRejectReason;
import com.dotran.oms.order.domain.exception.CustomerCancelException;
import com.dotran.oms.order.domain.model.Order;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.time.Clock;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import static com.dotran.oms.order.application.service.order.StoreOrderFixtures.NOW;
import static com.dotran.oms.order.application.service.order.StoreOrderFixtures.awaiting;
import static com.dotran.oms.order.application.service.order.StoreOrderFixtures.seen;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class CancelOrderServiceTest {

    private final OrderRepository orders = mock(OrderRepository.class);
    private final CustomerOrderViewRepository views = mock(CustomerOrderViewRepository.class);
    private final OrderDecisionTransactions decisions = mock(OrderDecisionTransactions.class);
    private final CancelOrderService service = new CancelOrderService(orders, views, mock(TransactionTimeoutRepository.class),
            decisions, Clock.fixed(NOW.plusNanos(123_456_789), ZoneOffset.UTC));

    private static CancelOrderCmd cmd(Order o) {
        return new CancelOrderCmd(o.customerId(), o.customerId(), o.id());
    }

    private CustomerOrderView found(Order o) {
        CustomerOrderView view = mock(CustomerOrderView.class);
        when(orders.lockPlaced(o.id(), o.customerId())).thenReturn(Optional.of(o));
        when(views.find(o.customerId(), o.id())).thenReturn(Optional.of(view));
        return view;
    }

    private void refused(Order o, String code) {
        found(o);
        assertThatThrownBy(() -> service.cancel(cmd(o))).isInstanceOfSatisfying(CustomerCancelException.class,
                e -> assertThat(e.getCode()).isEqualTo(code));
        verifyNoInteractions(decisions);
    }

    @Test
    @DisplayName("a placed order, its stock confirmed or being confirmed: cancelled, with the time as Postgres stores it")
    void applies() {
        for (Order o : new Order[]{awaiting(), seen(OrderStatus.PLACED, StockState.CONFIRM_SENT, null, null)}) {
            CustomerOrderView view = found(o);
            assertThat(service.cancel(cmd(o))).isSameAs(view);
            verify(decisions).cancel(o, NOW.plusNanos(123_456_000));
        }
    }

    @Test
    @DisplayName("cancelled already, whoever did it: answered again, nothing written")
    void repeated() {
        Order o = seen(OrderStatus.CANCELLED, StockState.RELEASED, null, null);
        CustomerOrderView view = found(o);
        assertThat(service.cancel(cmd(o))).isSameAs(view);
        verifyNoInteractions(decisions);
    }

    @ParameterizedTest
    @EnumSource(value = OrderStatus.class, names = {"ACCEPTED", "PREPARING", "READY", "DELIVERING", "DELIVERED", "COMPLETED",
            "DELIVERY_FAILED"})
    @DisplayName("accepted or further on: ORDER_ACCEPTED")
    void accepted(OrderStatus status) {
        refused(seen(status, StockState.CONFIRMED, null, null), "ORDER_ACCEPTED");
    }

    @ParameterizedTest
    @EnumSource(value = StoreRejectReason.class, names = {"TOO_BUSY", "ACCEPT_TIMEOUT"})
    @DisplayName("rejected by the store or for its deadline: ORDER_REJECTED")
    void rejected(StoreRejectReason reason) {
        refused(seen(OrderStatus.REJECTED, StockState.RELEASE_SENT, reason, null), "ORDER_REJECTED");
    }

    @Test
    @DisplayName("the page shows another user: SIGNED_IN_USER_CHANGED before anything is read")
    void otherUser() {
        Order o = awaiting();
        CustomerId minh = CustomerId.of(UUID.randomUUID());
        assertThatThrownBy(() -> service.cancel(new CancelOrderCmd(minh, o.customerId(), o.id())))
                .isInstanceOfSatisfying(CustomerCancelException.class,
                        e -> assertThat(e.getCode()).isEqualTo("SIGNED_IN_USER_CHANGED"));
        verifyNoInteractions(orders, views, decisions);
    }

    @Test
    @DisplayName("not this customer's placed order: NotFoundException with the message of the read")
    void missing() {
        Order o = awaiting();
        when(orders.lockPlaced(o.id(), o.customerId())).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.cancel(cmd(o))).isInstanceOf(NotFoundException.class).hasMessage("Order not found");
        verifyNoInteractions(decisions);
    }
}
