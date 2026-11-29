package com.dotran.oms.order.application.service.order;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.exception.NotFoundException;
import com.dotran.oms.order.application.command.order.ListStoreOrdersCmd;
import com.dotran.oms.order.application.command.order.StoreOrderRef;
import com.dotran.oms.order.application.dto.order.StoreOrderList;
import com.dotran.oms.order.application.service.checkout.CheckoutTransactions;
import com.dotran.oms.order.application.usecase.order.AcceptOrderUseCase;
import com.dotran.oms.order.application.usecase.order.GetStoreOrderUseCase;
import com.dotran.oms.order.application.usecase.order.ListStoreOrdersUseCase;
import com.dotran.oms.order.application.usecase.order.RejectOrderUseCase;
import com.dotran.oms.order.domain.model.Order;
import com.dotran.oms.order.infrastructure.message.StockReplyConsumers;
import com.dotran.oms.order.support.PostgresIT;
import com.dotran.oms.order.support.Sagas;
import com.dotran.oms.order.support.WalSlot;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * System rule 4 on Postgres: an order waiting for store A of merchant M, addressed (a) as another merchant's with A's
 * id, (b) as M's other store B. Every read is empty or 404 and every write 404 with nothing written: no history row, no
 * message (as Debezium would read it), the slot and the order unchanged.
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

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"another merchant, the right store", "the right merchant, another of its stores"})
    void foreignScope(String scope) throws Exception {
        boolean otherMerchant = scope.startsWith("another merchant");
        MerchantId m = otherMerchant ? MerchantId.of(UUID.randomUUID()) : a.merchantId();
        StoreId s = otherMerchant ? a.storeId() : StoreId.of(storeB);
        StoreOrderRef ref = new StoreOrderRef(m, s, a.id());
        int history = count("SELECT count(*) FROM order_transitions");

        for (StoreOrderList list : StoreOrderList.values()) {
            assertThat(listOrders.list(new ListStoreOrdersCmd(m, s, list, 50, null)).items())
                    .as(list.name()).noneMatch(v -> v.id().equals(a.id().getValue()));
        }
        assertThatThrownBy(() -> getOrder.get(ref)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> acceptOrder.accept(ref)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> rejectOrder.reject(ref, "OTHER")).isInstanceOf(NotFoundException.class);

        assertThat(count("SELECT count(*) FROM order_transitions")).isEqualTo(history);
        assertThat(wal.changes()).noneMatch(WalSlot.Change::isOutbox);
        assertThat(count("SELECT placed_count FROM store_day_counters WHERE store_id = ?", storeA)).isEqualTo(1);
        assertThat(count("SELECT placed_count FROM store_day_counters WHERE store_id = ?", storeB)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT status || '/' || stock_state FROM orders WHERE store_id IN (?, ?) "
                + "GROUP BY 1", String.class, storeA, storeB)).isEqualTo("PLACED/CONFIRMED");
    }
}
