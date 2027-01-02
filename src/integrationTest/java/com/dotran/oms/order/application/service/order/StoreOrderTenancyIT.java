package com.dotran.oms.order.application.service.order;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.exception.NotFoundException;
import com.dotran.oms.order.application.command.order.ListStoreOrdersCmd;
import com.dotran.oms.order.application.command.order.StoreOrderRef;
import com.dotran.oms.order.application.dto.order.StoreOrderList;
import com.dotran.oms.order.application.service.checkout.CheckoutTransactions;
import com.dotran.oms.order.application.usecase.order.AcceptOrderUseCase;
import com.dotran.oms.order.application.usecase.order.AdvanceOrderUseCase;
import com.dotran.oms.order.application.usecase.order.GetStoreOrderUseCase;
import com.dotran.oms.order.application.usecase.order.ListStoreOrdersUseCase;
import com.dotran.oms.order.application.usecase.order.RejectOrderUseCase;
import com.dotran.oms.order.domain.enums.PreparationStep;
import com.dotran.oms.order.domain.model.Order;
import com.dotran.oms.order.infrastructure.message.StockReplyConsumers;
import com.dotran.oms.order.support.PostgresIT;
import com.dotran.oms.order.support.Sagas;
import com.dotran.oms.order.support.WalSlot;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * System rule 4 and the store guard on Postgres: an order waiting for store A of merchant M, addressed by M's OWNER as
 * another merchant's or as M's other store B, and by callers whose access does not cover A (no membership, STAFF of B
 * only, REMOVED, OWNER of another merchant). Every read is 404 or shows nothing of the order, every write 404 with
 * nothing written: no history row, no message (as Debezium would read it), the slot and the order unchanged.
 */
class StoreOrderTenancyIT extends PostgresIT {

    @Autowired
    private StockReplyConsumers consumers;
    @Autowired
    private CheckoutTransactions transactions;
    @Autowired
    private ListStoreOrdersUseCase listOrders;
    @Autowired
    private GetStoreOrderUseCase getOrder;
    @Autowired
    private AcceptOrderUseCase acceptOrder;
    @Autowired
    private RejectOrderUseCase rejectOrder;
    @Autowired
    private AdvanceOrderUseCase advanceOrder;

    private final UUID merchant = UUID.randomUUID();
    private final UUID storeA = UUID.randomUUID();
    private final UUID storeB = UUID.randomUUID(); // M's other store, with an order of its own
    private Order a;
    private WalSlot wal;

    @BeforeEach
    void setUp() throws Exception {
        var placed = Sagas.place(transactions, UUID.randomUUID(), merchant, storeA, storeB);
        a = placed.order(storeA);
        for (Order o : placed.orders()) {
            Sagas.deliver(consumers, Sagas.reserved(o));
        }
        for (Order o : placed.orders()) {
            Sagas.deliver(consumers, Sagas.confirmed(o));
        }
        wal = WalSlot.create(jdbc, "order_tenancy_it");
    }

    @AfterEach
    void dropSlot() {
        wal.drop();
    }

    /**
     * Every read is 404 (or, when {@code listMayBeEmpty}, a list without A's order), every write 404 with nothing
     * written.
     */
    private void refused(StoreOrderRef ref, UserId user, boolean listMayBeEmpty) throws Exception {
        int history = count("SELECT count(*) FROM order_transitions");
        for (StoreOrderList list : StoreOrderList.values()) {
            Object outcome;
            try {
                outcome = listOrders.list(new ListStoreOrdersCmd(ref.merchantId(), ref.storeId(), list, 50, null, user))
                        .items();
            } catch (NotFoundException e) {
                outcome = e;
            }
            if (!listMayBeEmpty) {
                assertThat(outcome).as(list.name() + ": the guard refuses the list").isInstanceOf(NotFoundException.class);
            }
            assertThat(outcome).as(list.name()).satisfiesAnyOf(
                    o -> assertThat(o).isInstanceOf(NotFoundException.class),
                    o -> assertThat((java.util.List<?>) o).noneMatch(v ->
                            ((com.dotran.oms.order.application.dto.order.StoreOrderView) v).id().equals(a.id().getValue())));
        }
        assertThatThrownBy(() -> getOrder.get(ref, user)).isInstanceOf(NotFoundException.class)
                .hasMessage("Order not found");
        assertThatThrownBy(() -> acceptOrder.accept(ref, user)).isInstanceOf(NotFoundException.class)
                .hasMessage("Order not found");
        assertThatThrownBy(() -> rejectOrder.reject(ref, "OTHER", user)).isInstanceOf(NotFoundException.class)
                .hasMessage("Order not found");

        for (PreparationStep step : PreparationStep.values()) {
            assertThatThrownBy(() -> advanceOrder.advance(ref, step, user)).isInstanceOf(NotFoundException.class)
                    .hasMessage("Order not found");
        }

        assertThat(count("SELECT count(*) FROM order_transitions")).isEqualTo(history);
        assertThat(wal.changes()).noneMatch(WalSlot.Change::isOutbox);
        assertThat(count("SELECT placed_count FROM store_day_counters WHERE store_id = ?", storeA)).isEqualTo(1);
        assertThat(count("SELECT placed_count FROM store_day_counters WHERE store_id = ?", storeB)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT status || '/' || stock_state FROM orders WHERE store_id IN (?, ?) "
                + "GROUP BY 1", String.class, storeA, storeB)).isEqualTo("PLACED/CONFIRMED");
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"another merchant, the right store", "the right merchant, another of its stores"})
    @DisplayName("the OWNER of M addressing A's order through another merchant or M's other store: refused, nothing written")
    void foreignScope(String scope) throws Exception {
        boolean otherMerchant = scope.startsWith("another merchant");
        MerchantId m = otherMerchant ? MerchantId.of(UUID.randomUUID()) : a.merchantId();
        StoreId s = otherMerchant ? a.storeId() : StoreId.of(storeB);
        // another merchant: the guard refuses (404); M's other store: the OWNER may act, the query shows nothing of A
        refused(new StoreOrderRef(m, s, a.id()), ownerOf(a.merchantId()), !otherMerchant);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"no membership", "STAFF of store B only", "REMOVED member", "OWNER of another merchant"})
    @DisplayName("the store guard on Postgres: a caller whose access does not cover store A is refused, nothing written")
    void noAccess(String who) throws Exception {
        UserId user = UserId.of("kc-" + who.replace(' ', '-'));
        switch (who) {
            case "STAFF of store B only" -> grantAccess(user.getValue(), merchant, "STAFF", false, true, storeB);
            case "REMOVED member" -> grantAccess(user.getValue(), merchant, "STAFF", false, false);
            case "OWNER of another merchant" -> grantAccess(user.getValue(), UUID.randomUUID(), "OWNER", true, true);
            default -> { }
        }
        refused(new StoreOrderRef(a.merchantId(), a.storeId(), a.id()), user, false);
        assertThat(count("SELECT count(*) FROM order_transitions WHERE actor_user_id IS NOT NULL")).isZero();
    }

    @org.junit.jupiter.api.Test
    @DisplayName("positive control: STAFF of store A reads and accepts A's order; the history row names it")
    void staffOfTheStore() {
        UserId hoa = UserId.of("kc-hoa");
        grantAccess(hoa.getValue(), merchant, "STAFF", false, true, storeA);
        StoreOrderRef ref = new StoreOrderRef(a.merchantId(), a.storeId(), a.id());
        assertThat(getOrder.get(ref, hoa).id()).isEqualTo(a.id().getValue());
        acceptOrder.accept(ref, hoa);
        assertThat(jdbc.queryForObject("SELECT actor_user_id FROM order_transitions WHERE order_id = ? "
                + "AND to_status = 'ACCEPTED'", String.class, a.id().getValue())).isEqualTo("kc-hoa");
    }
}
