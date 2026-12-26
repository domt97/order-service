package com.dotran.oms.order.application.service.checkout;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import com.dotran.oms.order.domain.valueobject.DeliveryFee;
import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.core.domain.id.EventId;
import com.dotran.oms.order.application.command.checkout.PlaceCheckoutCmd;
import com.dotran.oms.order.application.dto.quote.OrderQuote;
import com.dotran.oms.order.common.id.CartId;
import com.dotran.oms.order.domain.model.Checkout;
import com.dotran.oms.order.domain.valueobject.Acceptance;
import com.dotran.oms.order.support.Checkouts;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThat;

class PlacementPlannerTest {

    private static final Map<UUID, DeliveryFee> FEES =
            Map.of(Checkouts.STORE, new DeliveryFee(new BigDecimal("25000"), "VND"));

    private static OrderQuote quote(boolean autoAccept, Integer preparationMinutes) {
        return new OrderQuote("ACTIVE", "VND", true, List.of(), List.of(new OrderQuote.SkuQuote("TS-M", true,
                Checkouts.PRODUCT, "ACTIVE", "ACTIVE", "VND", "Tee", "M", new BigDecimal("25000"))), "HCM01",
                "Asia/Ho_Chi_Minh", LocalDate.of(2026, 11, 16), 40, autoAccept, preparationMinutes, "Ben Thanh", null);
    }

    @ParameterizedTest(name = "autoAccept={0}, preparation={1} → {2}")
    @CsvSource(nullValues = "null", value = {"true, 15, 15", "false, 20, 20", "true, null, null", "false, 0, null",
            "true, -1, null"})
    void acceptanceSnapshot(boolean autoAccept, Integer preparation, Integer stored) {
        PlaceCheckoutCmd cmd = Checkouts.valid().build();
        Checkout checkout = Checkout.pending(CustomerId.of(Checkouts.CUSTOMER), CartId.of(UUID.randomUUID()), 3,
                "a".repeat(64), EventId.of(UUID.randomUUID()), Checkouts.NOW, Checkouts.NOW,
                Checkouts.NOW.plusSeconds(150));
        var plan = new PlacementPlanner().plan(checkout, cmd, Map.of(Checkouts.STORE, quote(autoAccept, preparation)), FEES,
                Checkouts.NOW);
        assertThat(plan.orders()).singleElement().satisfies(s ->
                assertThat(s.acceptance()).isEqualTo(Acceptance.snapshot(autoAccept, stored)));
    }

    @ParameterizedTest(name = "note={0}")
    @CsvSource(nullValues = "null", value = {"null", "' no ice '"})
    void noteCopied(String note) {
        PlaceCheckoutCmd cmd = Checkouts.valid().stores(List.of(
                Checkouts.store(Checkouts.STORE, Checkouts.line("TS-M", note)))).build();
        Checkout checkout = Checkout.pending(CustomerId.of(Checkouts.CUSTOMER), CartId.of(UUID.randomUUID()), 3,
                "a".repeat(64), EventId.of(UUID.randomUUID()), Checkouts.NOW, Checkouts.NOW,
                Checkouts.NOW.plusSeconds(150));
        var plan = new PlacementPlanner().plan(checkout, cmd, Map.of(Checkouts.STORE, quote(false, null)), FEES,
                Checkouts.NOW);
        assertThat(plan.orders()).singleElement().satisfies(o -> assertThat(o.lines()).singleElement()
                .satisfies(l -> assertThat(l.note()).isEqualTo(note)));
    }

    @Test
    @DisplayName("the store's name and the confirmed fee go on the order; the items total stays without the fee (BR-PRC-03)")
    void feeAndStoreName() {
        PlaceCheckoutCmd cmd = Checkouts.valid().build();
        Checkout checkout = Checkout.pending(CustomerId.of(Checkouts.CUSTOMER), CartId.of(UUID.randomUUID()), 3,
                "a".repeat(64), EventId.of(UUID.randomUUID()), Checkouts.NOW, Checkouts.NOW,
                Checkouts.NOW.plusSeconds(150));
        var quotes = Map.of(Checkouts.STORE, quote(false, null));
        assertThat(new PlacementPlanner().plan(checkout, cmd, quotes, FEES, Checkouts.NOW).orders()).singleElement()
                .satisfies(o -> {
                    assertThat(o.storeName()).isEqualTo("Ben Thanh");
                    assertThat(o.deliveryFeeAmount()).isEqualByComparingTo("25000");
                    assertThat(o.deliveryFeeCurrency()).isEqualTo("VND");
                    assertThat(o.itemsTotal()).isEqualByComparingTo("25000");
                });
        assertThatThrownBy(() -> new PlacementPlanner().plan(checkout, cmd, quotes, Map.of(), Checkouts.NOW))
                .as("never an order without a fee").isInstanceOf(IllegalStateException.class);
    }
}
