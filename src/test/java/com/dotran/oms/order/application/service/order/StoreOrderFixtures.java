package com.dotran.oms.order.application.service.order;

import com.dotran.oms.order.domain.valueobject.DeliveryFee;
import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.ProductId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.order.application.command.order.StoreOrderRef;
import com.dotran.oms.order.application.dto.order.StoreOrderView;
import com.dotran.oms.order.common.id.CheckoutId;
import com.dotran.oms.order.domain.enums.OrderStatus;
import com.dotran.oms.order.domain.enums.StockState;
import com.dotran.oms.order.domain.enums.StoreRejectReason;
import com.dotran.oms.order.domain.model.Order;
import com.dotran.oms.order.domain.model.OrderLine;
import com.dotran.oms.order.domain.valueobject.Acceptance;
import com.dotran.oms.order.domain.valueobject.DeliverySnapshot;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** Orders a store can see, for the service tests. */
final class StoreOrderFixtures {

    static final Instant NOW = Instant.parse("2026-11-26T10:00:00Z");
    static final Instant DUE = NOW.plusSeconds(120);
    static final LocalDate DAY = LocalDate.of(2026, 11, 26);

    private StoreOrderFixtures() {
    }

    static Order seen(OrderStatus status, StockState stock, StoreRejectReason reason, Integer preparationMinutes) {
        Order o = Order.pending(CheckoutId.newId(), CustomerId.of(UUID.randomUUID()), MerchantId.of(UUID.randomUUID()),
                StoreId.of(UUID.randomUUID()), "HCM01", "Ben Thanh", DAY, "VND", UUID.randomUUID(),
                new DeliveryFee(new BigDecimal("25000"), "VND"),
                new DeliverySnapshot("Nguyen Van A", "0901234567", "1 Le Loi", null, "Ben Nghe", "1", "Ho Chi Minh",
                        null, "VN"),
                List.of(OrderLine.snapshot(UUID.randomUUID(), ProductId.of(UUID.randomUUID()), "TS-M", "Tee", null, 1,
                        new BigDecimal("10000"), "VND", 0, null)), Acceptance.manual(),
                NOW.minusSeconds(600));
        Acceptance acceptance = new Acceptance(false, preparationMinutes, DUE, null, null, null, reason);
        return new Order(o.id(), o.checkoutId(), o.customerId(), o.merchantId(), o.storeId(), o.storeCode(), o.storeName(),
                o.localDate(), 1, "HCM01-261126-001", status, stock, null, null,
                stock.requiresDueTime() ? DUE : null, 0, null, null, o.currency(), o.itemsTotal(), o.deliveryQuoteId(),
                null, null, o.delivery(), o.lines(), NOW.minusSeconds(400), NOW.minusSeconds(180), acceptance,
                o.createdAt(), o.createdAt());
    }

    static Order awaiting() {
        return seen(OrderStatus.PLACED, StockState.CONFIRMED, null, 15);
    }

    static StoreOrderRef ref(Order o) {
        return new StoreOrderRef(o.merchantId(), o.storeId(), o.id());
    }

    static StoreOrderView view(Order o) {
        return new StoreOrderView(o.id().getValue(), o.orderNumber(), o.status(), o.placedAt(), o.confirmedAt(),
                o.acceptance().acceptDueAt(), null, null, null, null, null, null, null, null, null,
                o.currency(), o.itemsTotal(), null, null, List.of());
    }
}
