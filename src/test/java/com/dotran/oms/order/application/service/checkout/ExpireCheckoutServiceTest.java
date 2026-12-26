package com.dotran.oms.order.application.service.checkout;

import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.core.exception.NotFoundException;
import com.dotran.oms.order.application.command.checkout.ExpireCheckoutCmd;
import com.dotran.oms.order.application.dto.checkout.CheckoutOutcome;
import com.dotran.oms.order.application.metrics.CheckoutMetrics;
import com.dotran.oms.order.application.repository.CheckoutRepository;
import com.dotran.oms.order.application.repository.OrderRepository;
import com.dotran.oms.order.common.id.CartId;
import com.dotran.oms.order.common.id.CheckoutId;
import com.dotran.oms.core.domain.id.EventId;
import com.dotran.oms.order.domain.enums.CheckoutStatus;
import com.dotran.oms.order.domain.enums.RejectionCode;
import com.dotran.oms.order.domain.model.Checkout;
import com.dotran.oms.order.domain.valueobject.RejectionReason;
import com.dotran.oms.order.support.Checkouts;
import com.dotran.oms.order.support.MutableClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.transaction.annotation.Transactional;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static com.dotran.oms.order.support.Checkouts.NOW;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("ExpireCheckoutService (by-key/expire)")
class ExpireCheckoutServiceTest {

    private static final CustomerId CUSTOMER = CustomerId.of(Checkouts.CUSTOMER);
    private static final CartId CART = CartId.of(Checkouts.CART);
    private static final ExpireCheckoutCmd CMD = new ExpireCheckoutCmd(CUSTOMER, CART, 3);

    @Mock private CheckoutRepository checkouts;
    @Mock private OrderRepository orders;
    @Mock private CheckoutTransactions transactions;
    @Mock private CheckoutMetrics metrics;

    private ExpireCheckoutService service;

    @BeforeEach
    void setUp() {
        service = new ExpireCheckoutService(checkouts, orders, transactions, metrics, new MutableClock(NOW));
    }

    private static Checkout stored(CheckoutStatus status, List<RejectionReason> reasons) {
        return new Checkout(CheckoutId.newId(), CUSTOMER, CART, 3, status, "a".repeat(64), reasons,
                EventId.of(UUID.randomUUID()), NOW, NOW, NOW.plusSeconds(150), null, NOW);
    }

    @Test
    @DisplayName("no row: EXPIRED stored for this key and customer, counted, answered with the reason EXPIRED")
    void storesExpired() {
        when(checkouts.findByKey(CART, 3, CUSTOMER)).thenReturn(Optional.empty());
        when(transactions.storeExpired(any())).thenReturn(true);

        CheckoutOutcome outcome = service.expire(CMD);

        ArgumentCaptor<Checkout> row = ArgumentCaptor.forClass(Checkout.class);
        verify(transactions).storeExpired(row.capture());
        assertThat(row.getValue().customerId()).isEqualTo(CUSTOMER);
        assertThat(row.getValue().cartId()).isEqualTo(CART);
        assertThat(row.getValue().cartVersion()).isEqualTo(3);
        assertThat(row.getValue().createdAt()).isEqualTo(NOW);
        assertThat(outcome).isEqualTo(new CheckoutOutcome(CheckoutStatus.EXPIRED, row.getValue().id(), List.of(),
                List.of(RejectionReason.checkout(RejectionCode.EXPIRED))));
        verify(metrics).expired();
        verifyNoInteractions(orders);
    }

    @ParameterizedTest
    @EnumSource(value = CheckoutStatus.class, names = {"REJECTED", "STALE", "EXPIRED"})
    @DisplayName("a rejected, stale or expired row: its own reasons; nothing written or counted")
    void storedReasons(CheckoutStatus status) {
        Checkout row = stored(status, List.of(RejectionReason.store(RejectionCode.STORE_CLOSED, Checkouts.STORE)));
        when(checkouts.findByKey(CART, 3, CUSTOMER)).thenReturn(Optional.of(row));
        assertThat(service.expire(CMD))
                .isEqualTo(new CheckoutOutcome(status, row.id(), List.of(), row.reasons()));
        verifyNoInteractions(transactions, metrics, orders);
    }

    @Test
    @DisplayName("a PENDING row: both lists empty, nothing written")
    void pending() {
        Checkout row = stored(CheckoutStatus.PENDING, null);
        when(checkouts.findByKey(CART, 3, CUSTOMER)).thenReturn(Optional.of(row));
        assertThat(service.expire(CMD))
                .isEqualTo(new CheckoutOutcome(CheckoutStatus.PENDING, row.id(), List.of(), List.of()));
        verifyNoInteractions(transactions, metrics, orders);
    }

    @Test
    @DisplayName("lost the insert to a placement of this customer: its row is answered, not counted")
    void lostInsert() {
        Checkout row = stored(CheckoutStatus.PENDING, null);
        when(checkouts.findByKey(CART, 3, CUSTOMER)).thenReturn(Optional.empty(), Optional.of(row));
        when(transactions.storeExpired(any())).thenReturn(false);
        assertThat(service.expire(CMD).checkoutId()).isEqualTo(row.id());
        verifyNoInteractions(metrics);
    }

    @Test
    @DisplayName("the key belongs to another customer (insert refused, still not found): NotFoundException without the ids")
    void otherCustomer() {
        when(checkouts.findByKey(CART, 3, CUSTOMER)).thenReturn(Optional.empty());
        when(transactions.storeExpired(any())).thenReturn(false);
        assertThatThrownBy(() -> service.expire(CMD)).isInstanceOf(NotFoundException.class)
                .hasMessage("Checkout not found");
        verifyNoInteractions(metrics);
    }

    @Test
    @DisplayName("a lock timeout goes to the caller; nothing counted")
    void lockTimeout() {
        when(checkouts.findByKey(CART, 3, CUSTOMER)).thenReturn(Optional.empty());
        when(transactions.storeExpired(any())).thenThrow(new CannotAcquireLockException("lock"));
        assertThatThrownBy(() -> service.expire(CMD)).isInstanceOf(CannotAcquireLockException.class);
        verifyNoInteractions(metrics);
    }

    @Test
    @DisplayName("not @Transactional: a lost insert is read again after the other transaction committed")
    void notTransactional() {
        assertThat(ExpireCheckoutService.class.getAnnotation(Transactional.class)).isNull();
        assertThat(Arrays.stream(ExpireCheckoutService.class.getDeclaredMethods())
                .map(m -> m.getAnnotation(Transactional.class))).allMatch(a -> a == null);
    }
}
