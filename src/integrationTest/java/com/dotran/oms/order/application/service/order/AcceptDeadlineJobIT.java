package com.dotran.oms.order.application.service.order;

import com.dotran.oms.order.application.command.order.StoreOrderRef;
import com.dotran.oms.order.application.service.checkout.CheckoutTransactions;
import com.dotran.oms.order.application.usecase.order.AcceptOrderUseCase;
import com.dotran.oms.order.application.usecase.order.RejectOrderUseCase;
import com.dotran.oms.order.application.usecase.order.RejectOverdueOrdersUseCase;
import com.dotran.oms.order.application.usecase.order.RejectOverdueOrdersUseCase.RunResult;
import com.dotran.oms.order.domain.exception.StoreDecisionException;
import com.dotran.oms.order.domain.model.Order;
import com.dotran.oms.order.domain.valueobject.Acceptance;
import com.dotran.oms.order.infrastructure.message.StockReplyConsumers;
import com.dotran.oms.order.support.ContractSchemaFiles;
import com.dotran.oms.order.support.PostgresIT;
import com.dotran.oms.order.support.Sagas;
import com.dotran.oms.order.support.Sagas.Placed;
import com.dotran.oms.order.support.WalSlot;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The deadline job's service on Postgres (no scheduler: the test calls the run). */
class AcceptDeadlineJobIT extends PostgresIT {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Autowired
    private StockReplyConsumers consumers;
    @Autowired
    private CheckoutTransactions transactions;
    @Autowired
    private RejectOverdueOrdersUseCase job;
    @Autowired
    private AcceptOrderUseCase acceptOrder;
    @Autowired
    private RejectOrderUseCase rejectOrder;
    @Autowired
    private MeterRegistry registry;

    private WalSlot wal;
    private final UUID customer = UUID.randomUUID();
    private final UUID merchant = UUID.randomUUID();

    @BeforeEach
    void slot() {
        wal = WalSlot.create(jdbc, "order_deadline_job_it");
    }

    @AfterEach
    void dropSlot() {
        wal.drop();
    }

    /** One confirmed order per store (each in its own checkout), waiting or auto-accepted. */
    private Order confirmed(UUID store, boolean autoAccept) throws Exception {
        Placed p = Sagas.place(transactions, customer, merchant, s -> Acceptance.snapshot(autoAccept, null), store);
        Order o = p.order(store);
        Sagas.deliver(consumers, Sagas.reserved(o));
        Sagas.deliver(consumers, Sagas.confirmed(o));
        return o;
    }

    private void overdue(Order o) {
        jdbc.update("UPDATE orders SET accept_due_at = now() - INTERVAL '10 seconds' WHERE id = ?", o.id().getValue());
    }

    private String status(Order o) {
        return jdbc.queryForObject("SELECT status || '/' || stock_state FROM orders WHERE id = ?", String.class,
                o.id().getValue());
    }

    private List<JsonNode> releases() throws Exception {
        List<JsonNode> out = new ArrayList<>();
        for (WalSlot.Change c : wal.changes()) {
            if (c.isOutbox() && "INSERT".equals(c.op()) && c.data().contains("'ReleaseStockReservation'")) {
                out.add(JSON.readTree(c.payload()));
            }
        }
        return out;
    }

    private StoreOrderRef ref(Order o) {
        return new StoreOrderRef(o.merchantId(), o.storeId(), o.id());
    }

    private double gauge() {
        return registry.get("order.saga.acceptance.oldest.overdue.seconds").gauge().value();
    }

    @Test
    @DisplayName("overdue → REJECTED/RELEASE_SENT for ACCEPT_TIMEOUT by SYSTEM, Release (restock, valid), slot back; not yet due, auto-accepted and unconfirmed untouched")
    void rejectsOverdue() throws Exception {
        UUID storeA = UUID.randomUUID();
        Order late = confirmed(storeA, false);
        Order waiting = confirmed(UUID.randomUUID(), false);
        Order auto = confirmed(UUID.randomUUID(), true);
        Placed unconfirmed = Sagas.place(transactions, customer, merchant, UUID.randomUUID());
        Sagas.deliver(consumers, Sagas.reserved(unconfirmed.orders().get(0)));
        overdue(late);
        wal.changes();

        assertThat(job.run()).isEqualTo(RunResult.CLEAN);

        assertThat(status(late)).isEqualTo("REJECTED/RELEASE_SENT");
        assertThat(jdbc.queryForObject("SELECT reject_reason = 'ACCEPT_TIMEOUT' AND release_reason = 'ACCEPT_TIMEOUT' "
                + "AND release_restock AND decided_at IS NOT NULL AND stock_due_at IS NOT NULL FROM orders WHERE id = ?",
                Boolean.class, late.id().getValue())).isTrue();
        assertThat(count("SELECT count(*) FROM order_transitions WHERE order_id = ? AND to_status = 'REJECTED' AND "
                + "actor = 'SYSTEM' AND reason = 'ACCEPT_TIMEOUT' AND actor_user_id IS NULL", late.id().getValue()))
                .isEqualTo(1);
        assertThat(releases()).singleElement().satisfies(r -> {
            assertThat(ContractSchemaFiles.validate("ReleaseStockReservation", r)).isEmpty();
            assertThat(r.get("orderId").asText()).isEqualTo(late.id().getValue().toString());
            assertThat(r.get("restock").asBoolean()).isTrue();
            assertThat(r.get("reason").asText()).isEqualTo("ACCEPT_TIMEOUT");
        });
        assertThat(count("SELECT placed_count FROM store_day_counters WHERE store_id = ?", storeA)).isZero();
        assertThat(status(waiting)).isEqualTo("PLACED/CONFIRMED");
        assertThat(status(auto)).isEqualTo("ACCEPTED/CONFIRMED");
        assertThat(status(unconfirmed.orders().get(0))).isEqualTo("PLACED/CONFIRM_SENT");
        assertThat(gauge()).isGreaterThanOrEqualTo(10.0); // read at the start of the run, before the reject

        assertThatThrownBy(() -> acceptOrder.accept(ref(late), ownerOf(ref(late)))).isInstanceOf(StoreDecisionException.class)
                .extracting("code").isEqualTo("ACCEPT_WINDOW_CLOSED");
        assertThatThrownBy(() -> rejectOrder.reject(ref(late), "OTHER", ownerOf(ref(late)))).extracting("code")
                .isEqualTo("ACCEPT_WINDOW_CLOSED");
        assertThat(job.run()).isEqualTo(RunResult.CLEAN);
        assertThat(releases()).isEmpty();
        assertThat(gauge()).isZero(); // the earliest deadline left is ahead
    }

    @Test
    @DisplayName("kill switch: an overdue order keeps its stock, and the overdue gauge still shows it (the alert can fire)")
    void switchedOff(@Autowired OrderDecisionTransactions decisions,
                     @Autowired com.dotran.oms.order.application.metrics.SagaMetrics metrics) throws Exception {
        Order late = confirmed(UUID.randomUUID(), false);
        overdue(late);
        wal.changes();
        RejectOverdueOrdersService off = new RejectOverdueOrdersService(decisions,
                new com.dotran.oms.order.application.config.AcceptanceProperties(null,
                        new com.dotran.oms.order.application.config.AcceptanceProperties.Job(null, false, null, null)),
                metrics, java.time.Clock.systemUTC());
        assertThat(off.run()).isEqualTo(RunResult.DISABLED);
        assertThat(status(late)).isEqualTo("PLACED/CONFIRMED");
        assertThat(releases()).isEmpty();
        assertThat(gauge()).isGreaterThanOrEqualTo(10.0);
    }

    @Test
    @DisplayName("an order that fails is counted and left due (not deferred); the others of the run are rejected; it goes through once fixed")
    void rowFailure() throws Exception {
        Order bad = confirmed(UUID.randomUUID(), false);
        Order good = confirmed(UUID.randomUUID(), false);
        overdue(bad);
        jdbc.update("UPDATE orders SET accept_due_at = now() - INTERVAL '5 seconds' WHERE id = ?", good.id().getValue());
        var failures = registry.find("order.saga.job.failure").tags("job", "accept-deadline", "kind", "PERSISTENT")
                .counter();
        double before = failures == null ? 0 : failures.count();
        jdbc.execute("ALTER TABLE orders ADD CONSTRAINT ck_deadline_it CHECK (id <> '" + bad.id().getValue()
                + "' OR status <> 'REJECTED') NOT VALID");
        try {
            assertThat(job.run()).isEqualTo(RunResult.CLEAN);
            assertThat(status(bad)).isEqualTo("PLACED/CONFIRMED");
            assertThat(status(good)).isEqualTo("REJECTED/RELEASE_SENT");
            assertThat(registry.get("order.saga.job.failure").tags("job", "accept-deadline", "kind", "PERSISTENT")
                    .counter().count()).isEqualTo(before + 1);
            assertThat(jdbc.queryForObject("SELECT accept_due_at < now() FROM orders WHERE id = ?", Boolean.class,
                    bad.id().getValue())).isTrue();
            assertThat(count("SELECT count(*) FROM order_transitions WHERE order_id = ? AND to_status = 'REJECTED'",
                    bad.id().getValue())).isZero();
        } finally {
            jdbc.execute("ALTER TABLE orders DROP CONSTRAINT ck_deadline_it");
        }
        assertThat(job.run()).isEqualTo(RunResult.CLEAN);
        assertThat(status(bad)).isEqualTo("REJECTED/RELEASE_SENT");
    }
}
