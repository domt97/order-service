package com.dotran.oms.order.application.service.delivery;

import com.dotran.oms.core.domain.id.OrderId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.order.application.client.DeliveryPartnerClient.Booked;
import com.dotran.oms.order.application.command.delivery.ApplyDeliveryReportCmd;
import com.dotran.oms.order.application.dto.order.StoreOrderView;
import com.dotran.oms.order.application.repository.CustomerOrderViewRepository;
import com.dotran.oms.order.application.repository.DeliveryRepository.Claim;
import com.dotran.oms.order.application.repository.StoreOrderViewRepository;
import com.dotran.oms.order.application.service.stock.StockSagaTransactions;
import com.dotran.oms.order.application.usecase.delivery.ApplyDeliveryReportUseCase;
import com.dotran.oms.order.application.usecase.order.AdvanceOrderUseCase;
import com.dotran.oms.order.domain.enums.DeliveryReportType;
import com.dotran.oms.order.domain.enums.OrderStatus;
import com.dotran.oms.order.domain.enums.PreparationStep;
import com.dotran.oms.order.domain.model.Order;
import com.dotran.oms.order.infrastructure.client.MockDeliveryJob;
import com.dotran.oms.order.infrastructure.client.MockDeliveryProperties;
import com.dotran.oms.order.support.ContractSchemaFiles;
import com.dotran.oms.order.support.Sagas;
import com.dotran.oms.order.support.WalSlot;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.logging.LogLevel;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static com.dotran.oms.order.domain.enums.DeliveryReportType.DELIVERED;
import static com.dotran.oms.order.domain.enums.DeliveryReportType.FAILED;
import static com.dotran.oms.order.domain.enums.DeliveryReportType.PICKED_UP;
import static org.assertj.core.api.Assertions.assertThat;

/** The delivery partner's reports on Postgres (BR-FUL-03), in every order they can come, and the mock that sends them. */
class DeliveryReportIT extends AcceptedOrdersIT {

    @Autowired
    private ApplyDeliveryReportUseCase reports;
    @Autowired
    private DeliveryBookingTransactions transactions;
    @Autowired
    private AdvanceOrderUseCase advanceOrder;
    @Autowired
    private StockSagaTransactions saga;
    @Autowired
    private StoreOrderViewRepository storeViews;
    @Autowired
    private CustomerOrderViewRepository customerViews;

    private WalSlot wal;

    @BeforeEach
    void slot() {
        wal = WalSlot.create(jdbc, "order_delivery_report_it");
    }

    @AfterEach
    void drop() {
        wal.drop();
    }

    private void report(Order o, DeliveryReportType type) {
        report(o, type, type == DELIVERED ? "57000" : null);
    }

    private void report(Order o, DeliveryReportType type, String cash) {
        reports.apply(new ApplyDeliveryReportCmd(o.id(), type, cash == null ? null : new BigDecimal(cash)));
    }

    private void cancelledByStore(Order o) {
        // As the store's cancel will leave it; no use case writes it yet.
        jdbc.update("UPDATE orders SET status = 'CANCELLED', cancelled_at = now(), ended_at = now(), "
                + "cancel_reason = 'CUSTOMER_CANCELLED' WHERE id = ?", o.id().getValue());
    }

    private List<String> history(Order o) {
        return jdbc.queryForList("SELECT from_status || '>' || to_status || ' ' || actor || ' ' || reason FROM "
                + "order_transitions WHERE order_id = ? AND actor = 'PARTNER' AND actor_user_id IS NULL ORDER BY id",
                String.class, o.id().getValue());
    }

    private List<WalSlot.Change> sent() {
        return wal.changes().stream().filter(c -> c.isOutbox() && "INSERT".equals(c.op())).toList();
    }

    @Test
    @DisplayName("picked up, then delivered: both times, the history, the cash; repeated reports change nothing; nothing for inventory")
    void delivered() throws Exception {
        Order o = booked();
        advanceOrder.advance(ref(o), PreparationStep.READY, ownerOf(ref(o)));
        wal.changes();
        report(o, PICKED_UP);
        assertThat(state(o)).isEqualTo("DELIVERING/CONFIRMED");
        Object pickedUp = order(o).get("picked_up_at");
        assertThat(pickedUp).isNotNull();
        report(o, PICKED_UP);
        assertThat(order(o)).containsEntry("picked_up_at", pickedUp).containsEntry("ended_at", null);

        report(o, DELIVERED);
        assertThat(state(o)).isEqualTo("DELIVERED/CONFIRMED");
        Map<String, Object> after = order(o);
        assertThat(after.get("ended_at")).isNotNull();
        report(o, DELIVERED, "1");
        report(o, PICKED_UP);
        assertThat(order(o)).containsAllEntriesOf(Map.of("ended_at", after.get("ended_at"), "picked_up_at", pickedUp));
        assertThat((BigDecimal) row(o).get("cash_collected")).as("the first amount stays").isEqualByComparingTo("57000");
        assertThat(row(o)).containsEntry("state", "BOOKED").containsEntry("problem", null);
        assertThat(history(o)).containsExactly("READY>DELIVERING PARTNER PARTNER_PICKED_UP",
                "DELIVERING>DELIVERED PARTNER PARTNER_DELIVERED");
        assertThat(sent()).isEmpty();
        assertThat(storeViews.find(ref(o)).orElseThrow()).satisfies(v -> {
            assertThat(v.pickedUpAt()).isNotNull();
            assertThat(v.endedAt()).isNotNull();
        });
        assertThat(customerViews.find(o.customerId(), o.id()).orElseThrow()).satisfies(v -> {
            assertThat(v.readyAt()).isNotNull();
            assertThat(v.pickedUpAt()).isNotNull();
            assertThat(v.endedAt()).isNotNull();
            assertThat(v.cancelledAt()).isNull();
        });
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @DisplayName("not delivered, after or before the pick-up: one Release without putting the goods back, the daily slot stays used")
    void failed(boolean afterPickUp) throws Exception {
        Order o = booked();
        if (afterPickUp) {
            report(o, PICKED_UP);
        }
        wal.changes();
        report(o, FAILED);
        report(o, FAILED);
        assertThat(state(o)).isEqualTo("DELIVERY_FAILED/RELEASE_SENT");
        assertThat(order(o).get("ended_at")).isNotNull();
        assertThat(order(o).get("picked_up_at") != null).isEqualTo(afterPickUp);
        assertThat(count("SELECT placed_count FROM store_day_counters WHERE store_id = ?", store)).isEqualTo(1);
        List<WalSlot.Change> sent = sent();
        assertThat(sent).hasSize(1);
        release(sent.get(0));

        jdbc.update("UPDATE orders SET stock_due_at = now() - interval '1 second'");
        saga.resendDueBatch(Set.of());
        List<WalSlot.Change> again = sent();
        assertThat(again).as("asked again with the same reason").hasSize(1);
        release(again.get(0));

        Sagas.deliver(consumers, Sagas.released(o));
        assertThat(state(o)).isEqualTo("DELIVERY_FAILED/RELEASED");
        assertThat(history(o)).last().asString().endsWith(">DELIVERY_FAILED PARTNER PARTNER_FAILED");
    }

    private static void release(WalSlot.Change change) throws Exception {
        JsonNode json = new ObjectMapper().readTree(change.payload());
        assertThat(ContractSchemaFiles.validate("ReleaseStockReservation", json)).isEmpty();
        assertThat(json.get("restock").asBoolean()).isFalse();
        assertThat(json.get("reason").asText()).isEqualTo("DELIVERY_FAILED");
    }

    @Test
    @DisplayName("reports out of order: delivered before picked up counts, and the late pick-up only fills its time")
    void latePickUp() throws Exception {
        for (DeliveryReportType end : List.of(DELIVERED, FAILED)) {
            Order o = booked();
            report(o, end);
            String state = state(o);
            assertThat(order(o)).containsEntry("picked_up_at", null);
            report(o, PICKED_UP);
            Object first = order(o).get("picked_up_at");
            assertThat(first).isNotNull();
            assertThat(state(o)).isEqualTo(state);
            report(o, PICKED_UP);
            assertThat(order(o)).containsEntry("picked_up_at", first);
            assertThat(history(o)).hasSize(1);
            assertThat(row(o)).containsEntry("problem", null);
        }
    }

    @Test
    @DisplayName("contradictions: the first end stays, the problem is kept once, cash reported after a failure is kept too")
    void contradicting() throws Exception {
        Order failed = booked();
        report(failed, FAILED);
        report(failed, DELIVERED, "57000");
        assertThat(state(failed)).isEqualTo("DELIVERY_FAILED/RELEASE_SENT");
        assertThat(row(failed)).containsEntry("problem", "CONTRADICTING_REPORT");
        assertThat((BigDecimal) row(failed).get("cash_collected")).isEqualByComparingTo("57000");
        Object at = row(failed).get("problem_at");
        report(failed, DELIVERED, "57000");
        assertThat(row(failed)).containsEntry("problem_at", at);

        Order delivered = booked();
        report(delivered, DELIVERED, "50000");
        report(delivered, FAILED);
        assertThat(state(delivered)).isEqualTo("DELIVERED/CONFIRMED");
        assertThat(row(delivered)).containsEntry("problem", "CONTRADICTING_REPORT");
        assertThat((BigDecimal) row(delivered).get("cash_collected")).isEqualByComparingTo("50000");
    }

    @ParameterizedTest
    @EnumSource(DeliveryReportType.class)
    @DisplayName("any report on a cancelled order: the order and its booking stay, the problem and the cash are kept")
    void afterCancel(DeliveryReportType type) throws Exception {
        Order o = booked();
        cancelledByStore(o);
        jdbc.update("UPDATE deliveries SET state = 'CANCEL_DUE', next_at = now() WHERE order_id = ?", o.id().getValue());
        report(o, type);
        assertThat(state(o)).isEqualTo("CANCELLED/CONFIRMED");
        assertThat(row(o)).containsEntry("state", "CANCEL_DUE").containsEntry("problem", "REPORT_AFTER_CANCEL");
        assertThat(row(o).get("next_at")).isNotNull();
        assertThat(row(o).get("cash_collected") != null).isEqualTo(type == DELIVERED);
        assertThat(history(o)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"BOOK_DUE", "BOOK_REFUSED"})
    @DisplayName("a report on an order not known as booked proves the booking: it counts and the job asks no more")
    void provesBooking(String state) throws Exception {
        Order o = accepted();
        Claim running = transactions.claim().orElseThrow();
        if (state.equals("BOOK_REFUSED")) {
            transactions.refused(running);
        }
        report(o, PICKED_UP);
        assertThat(state(o)).isEqualTo("DELIVERING/CONFIRMED");
        assertThat(row(o)).containsEntry("state", "BOOKED").containsEntry("next_at", null);
        assertThat(row(o).get("booked_at")).isNotNull();
        job.run();
        assertThat(partner.bookings).isEmpty();
        assertThat(transactions.booked(running, "REF")).isFalse();
        assertThat(row(o)).containsEntry("partner_ref", "REF");
    }

    @Test
    @DisplayName("an order that does not exist, or was never booked: nothing happens, no error for the partner")
    void unknown() throws Exception {
        reports.apply(new ApplyDeliveryReportCmd(OrderId.of(UUID.randomUUID()), FAILED, null));
        Order waiting = waiting();
        report(waiting, PICKED_UP);
        assertThat(state(waiting)).isEqualTo("PLACED/CONFIRMED");
    }

    @Test
    @DisplayName("race of two reports, \"delivered\" and \"failed\": the first counts, the second is the problem")
    void reportRace() throws Exception {
        Order o = booked();
        assertThat(race(() -> {
            report(o, DELIVERED);
            return null;
        }, () -> {
            report(o, FAILED);
            return "done";
        })).isEqualTo("done");
        assertThat(state(o)).isEqualTo("DELIVERED/CONFIRMED");
        assertThat(row(o)).containsEntry("problem", "CONTRADICTING_REPORT");
    }

    @Test
    @DisplayName("race of the pick-up with the store's \"Ready\": one waits for the other, and the order is on its way")
    void readyRace() throws Exception {
        Order a = booked();
        UserId owner = ownerOf(ref(a));
        assertThat(race(() -> advanceOrder.advance(ref(a), PreparationStep.READY, owner), () -> {
            report(a, PICKED_UP);
            return "done";
        })).isEqualTo("done");
        assertThat(state(a)).isEqualTo("DELIVERING/CONFIRMED");
        assertThat(order(a).get("ready_at")).isNotNull();

        Order b = booked();
        Object answer = race(() -> {
            report(b, PICKED_UP);
            return null;
        }, () -> advanceOrder.advance(ref(b), PreparationStep.READY, owner));
        assertThat(answer).as("200, nothing changed").isInstanceOfSatisfying(StoreOrderView.class,
                v -> assertThat(v.status()).isEqualTo(OrderStatus.DELIVERING));
        assertThat(state(b)).isEqualTo("DELIVERING/CONFIRMED");
        assertThat(order(b)).containsEntry("ready_at", null);
    }

    @Test
    @DisplayName("race of a report with the booking's answer: no lock cycle, whoever is first")
    void bookingRace() throws Exception {
        Order a = accepted();
        Claim claim = transactions.claim().orElseThrow();
        assertThat(race(() -> {
            report(a, PICKED_UP);
            return null;
        }, () -> transactions.booked(claim, "R"))).isEqualTo(false);
        assertThat(row(a)).containsEntry("state", "BOOKED").containsEntry("partner_ref", "R");

        Order b = accepted();
        Claim second = transactions.claim().orElseThrow();
        assertThat(race(() -> transactions.booked(second, "S"), () -> {
            report(b, PICKED_UP);
            return "done";
        })).isEqualTo("done");
        assertThat(state(b)).isEqualTo("DELIVERING/CONFIRMED");
        assertThat(row(b)).containsEntry("state", "BOOKED").containsEntry("partner_ref", "S");
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    @DisplayName("a booking and a failed delivery with the root logger at TRACE print no name, phone or address")
    void nothingPersonalLogged(CapturedOutput output) throws Exception {
        Order o = accepted();
        partner.answer = b -> {
            assertThat(b.dropOff().phone()).as("it was read").isEqualTo("0901234567");
            return new Booked("R");
        };
        LoggingSystem logging = LoggingSystem.get(getClass().getClassLoader());
        int before = output.getAll().length();
        try {
            logging.setLogLevel(LoggingSystem.ROOT_LOGGER_NAME, LogLevel.TRACE);
            job.run();
            report(o, PICKED_UP);
            report(o, FAILED);
            assertThat(output.getAll().substring(before)).as("TRACE is on").contains(" TRACE ")
                    .contains("Delivery booked", "Report FAILED applied")
                    .doesNotContain("Le Loi", "Nguyen", "0901234567");
        } finally {
            logging.setLogLevel(LoggingSystem.ROOT_LOGGER_NAME, LogLevel.INFO);
        }
        assertThat(state(o)).isEqualTo("DELIVERY_FAILED/RELEASE_SENT");
    }

    private void mock(MockDeliveryProperties.Outcome outcome, Duration withoutReady, long secondsLater) {
        new MockDeliveryJob(new NamedParameterJdbcTemplate(jdbc), reports, new MockDeliveryProperties(
                Map.of("VND", new BigDecimal("25000")), true, false, outcome, Duration.ofSeconds(30), Duration.ofSeconds(60), withoutReady),
                Clock.offset(Clock.systemUTC(), Duration.ofSeconds(secondsLater))).run();
    }

    @Test
    @DisplayName("the mock: picked up 30 s after \"Ready\", delivered 60 s after the pick-up with the exact cash")
    void mockDelivers() throws Exception {
        Order o = booked();
        mock(MockDeliveryProperties.Outcome.DELIVERED, null, 1000);
        assertThat(state(o)).as("never without Ready").isEqualTo("ACCEPTED/CONFIRMED");
        advanceOrder.advance(ref(o), PreparationStep.READY, ownerOf(ref(o)));
        mock(MockDeliveryProperties.Outcome.DELIVERED, null, 20);
        assertThat(state(o)).isEqualTo("READY/CONFIRMED");
        mock(MockDeliveryProperties.Outcome.DELIVERED, null, 40);
        assertThat(state(o)).isEqualTo("DELIVERING/CONFIRMED");
        mock(MockDeliveryProperties.Outcome.DELIVERED, null, 50);
        assertThat(state(o)).isEqualTo("DELIVERING/CONFIRMED");
        mock(MockDeliveryProperties.Outcome.DELIVERED, null, 70);
        assertThat(state(o)).isEqualTo("DELIVERED/CONFIRMED");
        assertThat((BigDecimal) row(o).get("cash_collected")).isEqualByComparingTo("57000");
    }

    @Test
    @DisplayName("the mock's other endings: failed after and before the pick-up, a pick-up without \"Ready\", and only booked orders")
    void mockFails() throws Exception {
        Order o = booked();
        mock(MockDeliveryProperties.Outcome.FAILED, Duration.ofSeconds(60), 70);
        assertThat(state(o)).isEqualTo("DELIVERING/CONFIRMED");
        mock(MockDeliveryProperties.Outcome.FAILED, null, 200);
        assertThat(state(o)).isEqualTo("DELIVERY_FAILED/RELEASE_SENT");

        Order early = booked();
        wal.changes();
        mock(MockDeliveryProperties.Outcome.FAILED_BEFORE_PICK_UP, Duration.ofSeconds(60), 70);
        assertThat(sent()).singleElement().satisfies(c -> assertThat(c.correlation()).contains("requestId"));
        assertThat(state(early)).isEqualTo("DELIVERY_FAILED/RELEASE_SENT");
        assertThat(order(early)).containsEntry("picked_up_at", null);

        Order notBooked = accepted();
        mock(MockDeliveryProperties.Outcome.DELIVERED, Duration.ofSeconds(60), 1000);
        assertThat(state(notBooked)).isEqualTo("ACCEPTED/CONFIRMED");
    }
}
