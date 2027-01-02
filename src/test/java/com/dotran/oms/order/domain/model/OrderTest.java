package com.dotran.oms.order.domain.model;

import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.ProductId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.order.common.id.CheckoutId;
import com.dotran.oms.order.domain.enums.OrderStatus;
import com.dotran.oms.order.domain.enums.PreparationCheck;
import com.dotran.oms.order.domain.enums.PreparationStep;
import com.dotran.oms.order.domain.enums.StockState;
import com.dotran.oms.order.domain.enums.StoreDecisionCheck;
import com.dotran.oms.order.domain.enums.StoreRejectReason;
import com.dotran.oms.order.domain.valueobject.Acceptance;
import com.dotran.oms.order.domain.valueobject.DeliveryFee;
import com.dotran.oms.order.domain.valueobject.DeliverySnapshot;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OrderTest {

    private static final DeliverySnapshot DELIVERY = new DeliverySnapshot("Nguyen Van A", "0901234567", "1 Le Loi",
            null, "Ben Nghe", "1", "Ho Chi Minh", null, "VN");

    private static OrderLine line(String price, int qty) {
        return OrderLine.snapshot(UUID.randomUUID(), ProductId.of(UUID.randomUUID()), "SKU-" + price, "P", null, qty,
                new BigDecimal(price), "VND", 0, null);
    }

    @Test
    @DisplayName("pending: PENDING / RESERVE_SENT, no number, no fee, items total = sum of line totals")
    void pending() {
        Order o = Order.pending(CheckoutId.newId(), CustomerId.of(UUID.randomUUID()), MerchantId.of(UUID.randomUUID()),
                StoreId.of(UUID.randomUUID()), "HCM01", "Ben Thanh", LocalDate.of(2026, 11, 21), "VND",
                UUID.randomUUID(), new DeliveryFee(new BigDecimal("25000"), "VND"), DELIVERY,
                List.of(line("10000", 2), line("5000", 1)), Acceptance.manual(), Instant.EPOCH);
        assertThat(o.status()).isEqualTo(OrderStatus.PENDING);
        assertThat(o.stockState()).isEqualTo(StockState.RESERVE_SENT);
        assertThat(o.orderNumber()).isNull();
        assertThat(o.deliveryFeeAmount()).isEqualByComparingTo("25000");
        assertThat(o.stockDueAt()).isNull();
        assertThat(o.itemsTotal()).isEqualByComparingTo("25000");
    }

    @Test
    @DisplayName("an order needs a line; delivery data never appears in toString (BR-ORD-15)")
    void invariants() {
        assertThatThrownBy(() -> Order.pending(CheckoutId.newId(), CustomerId.of(UUID.randomUUID()), MerchantId.of(UUID.randomUUID()),
                StoreId.of(UUID.randomUUID()), "HCM01", "Ben Thanh", LocalDate.of(2026, 11, 21), "VND",
                UUID.randomUUID(), new DeliveryFee(new BigDecimal("25000"), "VND"), DELIVERY,
                List.of(), Acceptance.manual(), Instant.EPOCH))
                .isInstanceOf(IllegalArgumentException.class);
        Order o = Order.pending(CheckoutId.newId(), CustomerId.of(UUID.randomUUID()), MerchantId.of(UUID.randomUUID()),
                StoreId.of(UUID.randomUUID()), "HCM01", "Ben Thanh", LocalDate.of(2026, 11, 21), "VND",
                UUID.randomUUID(), new DeliveryFee(new BigDecimal("25000"), "VND"), DELIVERY,
                List.of(line("1", 1)), Acceptance.manual(), Instant.EPOCH);
        assertThat(o.toString()).doesNotContain("Nguyen", "0901234567", "Le Loi", "Ho Chi Minh");
    }

    private static final Instant DUE = Instant.parse("2026-11-26T10:05:00Z");

    /** An order the store could see (confirmed), in the given state and with the given store reject reason. */
    private static Order seen(OrderStatus status, StockState stock, StoreRejectReason reason) {
        Order o = Order.pending(CheckoutId.newId(), CustomerId.of(UUID.randomUUID()), MerchantId.of(UUID.randomUUID()),
                StoreId.of(UUID.randomUUID()), "HCM01", "Ben Thanh", LocalDate.of(2026, 11, 26), "VND",
                UUID.randomUUID(), new DeliveryFee(new BigDecimal("25000"), "VND"), DELIVERY,
                List.of(line("1", 1)), Acceptance.manual(), Instant.EPOCH);
        Acceptance acceptance = new Acceptance(false, null, DUE, null, null, null, reason);
        return new Order(o.id(), o.checkoutId(), o.customerId(), o.merchantId(), o.storeId(), o.storeCode(), o.storeName(),
                o.localDate(), 1, "HCM01-261126-0001", status, stock, null, null,
                stock.requiresDueTime() ? DUE : null, 0, null, null, o.currency(), o.itemsTotal(), o.deliveryQuoteId(),
                null, null, o.delivery(), o.lines(), Instant.EPOCH, DUE.minusSeconds(300), acceptance, Instant.EPOCH,
                Instant.EPOCH);
    }

    @Test
    @DisplayName("pending keeps the acceptance snapshot; the short form is a manual store without preparation time")
    void pendingSnapshot() {
        Order auto = Order.pending(CheckoutId.newId(), CustomerId.of(UUID.randomUUID()), MerchantId.of(UUID.randomUUID()),
                StoreId.of(UUID.randomUUID()), "HCM01", "Ben Thanh", LocalDate.of(2026, 11, 26), "VND",
                UUID.randomUUID(), new DeliveryFee(new BigDecimal("25000"), "VND"), DELIVERY,
                List.of(line("1", 1)), Acceptance.snapshot(true, 15), Instant.EPOCH);
        assertThat(auto.acceptance()).isEqualTo(new Acceptance(true, 15, null, null, null, null, null));
        Order manual = Order.pending(CheckoutId.newId(), CustomerId.of(UUID.randomUUID()), MerchantId.of(UUID.randomUUID()),
                StoreId.of(UUID.randomUUID()), "HCM01", "Ben Thanh", LocalDate.of(2026, 11, 26), "VND",
                UUID.randomUUID(), new DeliveryFee(new BigDecimal("25000"), "VND"), DELIVERY,
                List.of(line("1", 1)), Acceptance.manual(), Instant.EPOCH);
        assertThat(manual.acceptance()).isEqualTo(Acceptance.manual());
        assertThat(manual.visibleToStore()).isFalse();
    }

    @Test
    @DisplayName("accept: only strictly before the deadline; at or after it the window is closed")
    void acceptDeadline() {
        Order waiting = seen(OrderStatus.PLACED, StockState.CONFIRMED, null);
        assertThat(waiting.visibleToStore()).isTrue();
        assertThat(waiting.awaitingStore()).isTrue();
        assertThat(waiting.acceptCheck(DUE.minusMillis(1))).isEqualTo(StoreDecisionCheck.APPLY);
        assertThat(waiting.acceptCheck(DUE)).isEqualTo(StoreDecisionCheck.WINDOW_CLOSED);
        assertThat(waiting.acceptCheck(DUE.plusSeconds(1))).isEqualTo(StoreDecisionCheck.WINDOW_CLOSED);
    }

    @Test
    @DisplayName("accept of a waiting order without a deadline (unreachable since V5, kept fail-closed) is refused as window closed")
    void acceptWithoutDeadline() {
        Order o = seen(OrderStatus.PLACED, StockState.CONFIRMED, null);
        Order noDue = new Order(o.id(), o.checkoutId(), o.customerId(), o.merchantId(), o.storeId(), o.storeCode(), o.storeName(),
                o.localDate(), o.orderSeq(), o.orderNumber(), o.status(), o.stockState(), null, null, null, 0, null,
                null, o.currency(), o.itemsTotal(), o.deliveryQuoteId(), null, null, o.delivery(), o.lines(),
                o.placedAt(), o.confirmedAt(), Acceptance.manual(), o.createdAt(), o.updatedAt());
        assertThat(noDue.acceptCheck(Instant.EPOCH)).isEqualTo(StoreDecisionCheck.WINDOW_CLOSED);
    }

    @Test
    @DisplayName("accept and reject after a decision: repeat → ALREADY_DONE, the opposite or a timeout → refused")
    void decided() {
        Order accepted = seen(OrderStatus.ACCEPTED, StockState.CONFIRMED, null);
        assertThat(accepted.acceptCheck(DUE)).isEqualTo(StoreDecisionCheck.ALREADY_DONE);
        assertThat(accepted.rejectCheck()).isEqualTo(StoreDecisionCheck.ACCEPTED);

        Order byStaff = seen(OrderStatus.REJECTED, StockState.RELEASE_SENT, StoreRejectReason.TOO_BUSY);
        assertThat(byStaff.rejectCheck()).isEqualTo(StoreDecisionCheck.ALREADY_DONE);
        assertThat(byStaff.acceptCheck(Instant.EPOCH)).isEqualTo(StoreDecisionCheck.REJECTED_BY_STORE);

        Order timedOut = seen(OrderStatus.REJECTED, StockState.RELEASED, StoreRejectReason.ACCEPT_TIMEOUT);
        assertThat(timedOut.rejectCheck()).isEqualTo(StoreDecisionCheck.WINDOW_CLOSED);
        assertThat(timedOut.acceptCheck(Instant.EPOCH)).isEqualTo(StoreDecisionCheck.WINDOW_CLOSED);
    }

    @Test
    @DisplayName("reject: allowed while waiting, also after the deadline (before the job); other states are refused")
    void rejectStates() {
        assertThat(seen(OrderStatus.PLACED, StockState.CONFIRMED, null).rejectCheck())
                .isEqualTo(StoreDecisionCheck.APPLY);
        assertThat(seen(OrderStatus.PLACED, StockState.CONFIRM_SENT, null).rejectCheck())
                .isEqualTo(StoreDecisionCheck.NOT_ALLOWED);
        assertThat(seen(OrderStatus.PLACED, StockState.CONFIRM_SENT, null).acceptCheck(Instant.EPOCH))
                .isEqualTo(StoreDecisionCheck.NOT_ALLOWED);
        assertThat(seen(OrderStatus.REJECTED, StockState.RELEASE_SENT, null).rejectCheck())
                .isEqualTo(StoreDecisionCheck.NOT_ALLOWED);
        assertThat(seen(OrderStatus.CANCELLED, StockState.RELEASE_SENT, null).acceptCheck(Instant.EPOCH))
                .isEqualTo(StoreDecisionCheck.NOT_ALLOWED);
    }

    @Test
    @DisplayName("however far an accepted order has come: accept is a repeat, reject is refused as accepted")
    void decidedLongAgo() {
        for (OrderStatus later : List.of(OrderStatus.PREPARING, OrderStatus.READY, OrderStatus.DELIVERING,
                OrderStatus.DELIVERED, OrderStatus.COMPLETED, OrderStatus.DELIVERY_FAILED)) {
            Order o = seen(later, StockState.CONFIRMED, null);
            assertThat(o.acceptCheck(DUE)).as(later.name()).isEqualTo(StoreDecisionCheck.ALREADY_DONE);
            assertThat(o.rejectCheck()).as(later.name()).isEqualTo(StoreDecisionCheck.ACCEPTED);
        }
    }

    @Test
    @DisplayName("preparing and ready per status (BR-ORD-06): preparing may be skipped, a step behind the order is a repeat")
    void preparation() {
        Map<OrderStatus, PreparationCheck> preparing = Map.of(
                OrderStatus.PLACED, PreparationCheck.NOT_ACCEPTED, OrderStatus.ACCEPTED, PreparationCheck.APPLY,
                OrderStatus.PREPARING, PreparationCheck.ALREADY_DONE, OrderStatus.READY, PreparationCheck.ALREADY_DONE,
                OrderStatus.DELIVERING, PreparationCheck.ALREADY_DONE, OrderStatus.DELIVERED, PreparationCheck.ALREADY_DONE,
                OrderStatus.COMPLETED, PreparationCheck.ALREADY_DONE, OrderStatus.DELIVERY_FAILED, PreparationCheck.ALREADY_DONE,
                OrderStatus.REJECTED, PreparationCheck.REJECTED, OrderStatus.CANCELLED, PreparationCheck.CANCELLED);
        for (OrderStatus status : OrderStatus.values()) {
            Order o = seen(status, StockState.CONFIRMED, null);
            if (status == OrderStatus.PENDING) {
                assertThatThrownBy(() -> o.preparationCheck(PreparationStep.READY)).isInstanceOf(IllegalStateException.class);
                continue;
            }
            assertThat(o.preparationCheck(PreparationStep.PREPARING)).as(status.name()).isEqualTo(preparing.get(status));
            assertThat(o.preparationCheck(PreparationStep.READY)).as(status.name())
                    .isEqualTo(status == OrderStatus.PREPARING ? PreparationCheck.APPLY : preparing.get(status));
        }
    }
}
