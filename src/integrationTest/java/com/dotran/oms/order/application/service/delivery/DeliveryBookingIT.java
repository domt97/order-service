package com.dotran.oms.order.application.service.delivery;

import com.dotran.oms.order.application.client.DeliveryPartnerClient.Booked;
import com.dotran.oms.order.application.client.DeliveryPartnerClient.Booking;
import com.dotran.oms.order.application.client.DeliveryPartnerClient.Failed;
import com.dotran.oms.order.application.client.DeliveryPartnerClient.Refused;
import com.dotran.oms.order.application.repository.DeliveryRepository;
import com.dotran.oms.order.application.repository.DeliveryRepository.Claim;
import com.dotran.oms.order.application.repository.StoreOrderViewRepository;
import com.dotran.oms.order.application.usecase.delivery.BookDeliveriesUseCase.RunResult;
import com.dotran.oms.order.application.usecase.order.CancelOrderUseCase;
import com.dotran.oms.order.application.usecase.order.RejectOrderUseCase;
import com.dotran.oms.order.domain.enums.DriverSearch;
import com.dotran.oms.order.domain.model.Order;
import com.dotran.oms.order.domain.valueobject.Acceptance;
import com.dotran.oms.order.support.Orders;
import com.dotran.oms.order.support.Sagas;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The booking of accepted orders on Postgres (BR-FUL-03): the row written with the accept, and the job. */
class DeliveryBookingIT extends AcceptedOrdersIT {

    @Autowired
    private DeliveryBookings bookings;
    @Autowired
    private DeliveryBookingTransactions transactions;
    @Autowired
    private DeliveryRepository deliveries;
    @Autowired
    private StoreOrderViewRepository views;
    @Autowired
    private RejectOrderUseCase rejectOrder;
    @Autowired
    private CancelOrderUseCase cancelOrder;
    @Autowired
    private DataSource dataSource;

    private DriverSearch driver(Order o) {
        return views.find(ref(o)).orElseThrow().driver();
    }

    @Test
    @DisplayName("accepted by staff: one delivery to be booked with items and fee as cash; a repeated accept adds none")
    void staffAccept() throws Exception {
        Order o = accepted();
        assertThat(row(o)).containsEntry("state", "BOOK_DUE").containsEntry("attempts", 0).containsEntry("currency", "VND")
                .containsEntry("merchant_id", merchant);
        assertThat((BigDecimal) row(o).get("cash_amount")).isEqualByComparingTo("57000");
        acceptOrder.accept(ref(o), ownerOf(ref(o)));
        assertThat(count("SELECT count(*) FROM deliveries")).isEqualTo(1);
    }

    @Test
    @DisplayName("accepted by itself: the same; an order that waits, is rejected or cancelled has none")
    void autoAccept() throws Exception {
        Order o = confirmed(new Acceptance(true, 15, null, null, null, null, null));
        assertThat(state(o)).isEqualTo("ACCEPTED/CONFIRMED");
        assertThat(row(o)).containsEntry("state", "BOOK_DUE");
        waiting();
        Order rejected = waiting();
        rejectOrder.reject(ref(rejected), "TOO_BUSY", ownerOf(ref(rejected)));
        Order cancelled = waiting();
        cancelOrder.cancel(new com.dotran.oms.order.application.command.order.CancelOrderCmd(cancelled.customerId(),
                cancelled.customerId(), cancelled.id()));
        job.run();
        assertThat(count("SELECT count(*) FROM deliveries")).isEqualTo(1);
    }

    @Test
    @DisplayName("an order without a stored fee is accepted and not booked; the row is never written outside the accept's transaction")
    void noFee() throws Exception {
        Order o = waiting();
        jdbc.update("UPDATE orders SET delivery_fee_amount = NULL, delivery_fee_currency = NULL WHERE id = ?",
                o.id().getValue());
        acceptOrder.accept(ref(o), ownerOf(ref(o)));
        job.run();
        assertThat(state(o)).isEqualTo("ACCEPTED/CONFIRMED");
        assertThat(count("SELECT count(*) FROM deliveries")).isZero();
        assertThatThrownBy(() -> bookings.accepted(o, Instant.now())).isInstanceOf(IllegalTransactionStateException.class);
    }

    @Test
    @DisplayName("booked: the partner gets the address and the cash, without a transaction or a connection held")
    void bookedCall() throws Exception {
        Order o = accepted();
        List<Object> during = new ArrayList<>();
        partner.answer = b -> {
            during.add(TransactionSynchronizationManager.isActualTransactionActive());
            during.add(((HikariDataSource) dataSource).getHikariPoolMXBean().getActiveConnections());
            return new Booked("P-1");
        };
        assertThat(job.run()).isEqualTo(RunResult.CLEAN);
        assertThat(during).containsExactly(false, 0);
        Booking sent = partner.bookings.get(0);
        assertThat(sent.orderId()).isEqualTo(o.id());
        assertThat(sent.orderNumber()).isEqualTo(order(o).get("order_number"));
        assertThat(sent.dropOff()).isEqualTo(Orders.DELIVERY);
        assertThat(sent.cashAmount()).isEqualByComparingTo("57000");
        assertThat(row(o)).containsEntry("state", "BOOKED").containsEntry("partner_ref", "P-1").containsEntry("next_at", null)
                .containsEntry("attempts", 1);
        assertThat(row(o).get("booked_at")).isNotNull();
        job.run();
        assertThat(partner.bookings).hasSize(1);
        assertThat(driver(o)).isNull();
    }

    @Test
    @DisplayName("the partner is down: tried again later with the same order; the store reads it from the third failure; then booked")
    void retried() throws Exception {
        Order o = accepted();
        partner.answer = b -> new Failed("down");
        for (int attempt = 1; attempt <= 3; attempt++) {
            assertThat(driver(o)).as("before attempt " + attempt).isNull();
            Instant before = Instant.now();
            job.run();
            assertThat(row(o)).containsEntry("state", "BOOK_DUE").containsEntry("attempts", attempt);
            assertThat(((Timestamp) row(o).get("next_at")).toInstant()).isBetween(before.plusSeconds(30L << (attempt - 1)).minusMillis(1),
                    Instant.now().plusSeconds(30L << (attempt - 1)));
            job.run();
            assertThat(partner.bookings).as("not before its time").hasSize(attempt);
            due(o);
        }
        assertThat(driver(o)).isEqualTo(DriverSearch.SEARCHING);
        partner.answer = b -> new Booked(null);
        job.run();
        assertThat(row(o)).containsEntry("state", "BOOKED").containsEntry("partner_ref", null);
        assertThat(driver(o)).isNull();
        assertThat(partner.bookings).extracting(Booking::orderId).containsOnly(o.id());
    }

    @Test
    @DisplayName("refused: never tried again, and the store reads it while the order waits")
    void refused() throws Exception {
        Order o = accepted();
        partner.answer = b -> new Refused("out of reach");
        job.run();
        job.run();
        assertThat(partner.bookings).hasSize(1);
        assertThat(row(o)).containsEntry("state", "BOOK_REFUSED").containsEntry("next_at", null);
        assertThat(driver(o)).isEqualTo(DriverSearch.REFUSED);
        for (String status : List.of("PREPARING", "READY")) {
            jdbc.update("UPDATE orders SET status = ? WHERE id = ?", status, o.id().getValue());
            assertThat(driver(o)).as(status).isEqualTo(DriverSearch.REFUSED);
        }
        jdbc.update("UPDATE orders SET status = 'DELIVERING' WHERE id = ?", o.id().getValue());
        assertThat(driver(o)).as("no longer waiting for a driver").isNull();
    }

    @Test
    @DisplayName("an instance dies during the call: leased, then booked again; its late answer changes nothing but a missing partner number")
    void crash() throws Exception {
        Order o = accepted();
        Claim dead = transactions.claim().orElseThrow();
        job.run();
        assertThat(partner.bookings).as("leased").isEmpty();
        due(o);
        partner.answer = b -> new Booked(null);
        job.run();
        assertThat(partner.bookings).extracting(Booking::orderId).containsExactly(o.id());
        assertThat(row(o)).containsEntry("state", "BOOKED").containsEntry("attempts", 2);
        assertThat(transactions.refused(dead)).isFalse();
        assertThat(transactions.retry(dead)).isFalse();
        assertThat(row(o)).containsEntry("state", "BOOKED").containsEntry("partner_ref", null);
        assertThat(transactions.booked(dead, "LATE")).isFalse();
        assertThat(row(o)).containsEntry("partner_ref", "LATE").containsEntry("state", "BOOKED");
        transactions.booked(dead, "LATER");
        assertThat(row(o)).as("kept once known").containsEntry("partner_ref", "LATE");
    }

    @Test
    @DisplayName("the lease ended and another instance took the row: the first one's answer does not count")
    void newerClaim() throws Exception {
        Order o = accepted();
        Claim first = transactions.claim().orElseThrow();
        due(o);
        Claim second = transactions.claim().orElseThrow();
        assertThat(transactions.refused(first)).isFalse();
        assertThat(row(o)).containsEntry("state", "BOOK_DUE");
        assertThat(transactions.booked(second, "S")).isTrue();
    }

    @Test
    @DisplayName("two instances at once: every order booked once")
    void twoJobs() throws Exception {
        for (int i = 0; i < 6; i++) {
            accepted();
        }
        CountDownLatch both = new CountDownLatch(2);
        partner.answer = b -> {
            both.countDown(); // the first call of each instance waits for the other's
            try {
                both.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return new Booked(null);
        };
        Future<RunResult> a = other.submit(job::run);
        Future<RunResult> b = other.submit(job::run);
        assertThat(a.get(20, TimeUnit.SECONDS)).isEqualTo(RunResult.CLEAN);
        assertThat(b.get(20, TimeUnit.SECONDS)).isEqualTo(RunResult.CLEAN);
        assertThat(both.getCount()).isZero();
        assertThat(partner.bookings).hasSize(6).extracting(Booking::orderId).doesNotHaveDuplicates();
        assertThat(count("SELECT count(*) FROM deliveries WHERE state = 'BOOKED'")).isEqualTo(6);
    }

    @Test
    @DisplayName("accepted by an instance that knew no deliveries: the job adds the row and books it, in every status that waits for a driver")
    void missing() throws Exception {
        Order acceptedOne = accepted();
        Order preparing = accepted();
        Order ready = accepted();
        Order delivering = accepted();
        Order noFee = accepted();
        jdbc.update("UPDATE orders SET status = 'PREPARING' WHERE id = ?", preparing.id().getValue());
        jdbc.update("UPDATE orders SET status = 'READY' WHERE id = ?", ready.id().getValue());
        jdbc.update("UPDATE orders SET status = 'DELIVERING' WHERE id = ?", delivering.id().getValue());
        jdbc.update("UPDATE orders SET delivery_fee_amount = NULL, delivery_fee_currency = NULL WHERE id = ?",
                noFee.id().getValue());
        jdbc.update("DELETE FROM deliveries");
        job.run();
        assertThat(partner.bookings).extracting(Booking::orderId)
                .containsExactlyInAnyOrder(acceptedOne.id(), preparing.id(), ready.id());
        assertThat((BigDecimal) row(ready).get("cash_amount")).isEqualByComparingTo("57000");
        assertThat(row(ready)).containsEntry("merchant_id", merchant).containsEntry("state", "BOOKED");
        assertThat(transactions.addMissing(50)).isZero();
    }

    @Test
    @DisplayName("the search for missing deliveries passes over an order somebody else holds, and stops at its limit")
    void missingLocked() throws Exception {
        Order held = accepted();
        accepted();
        accepted();
        jdbc.update("DELETE FROM deliveries");
        tx.executeWithoutResult(s -> {
            jdbc.queryForList("SELECT id FROM orders WHERE id = ? FOR UPDATE", held.id().getValue());
            try {
                assertThat(other.submit(() -> transactions.addMissing(1)).get(10, TimeUnit.SECONDS)).isEqualTo(1);
                assertThat(other.submit(() -> transactions.addMissing(50)).get(10, TimeUnit.SECONDS)).isEqualTo(1);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        assertThat(count("SELECT count(*) FROM deliveries WHERE order_id = ?", held.id().getValue())).isZero();
        assertThat(transactions.addMissing(50)).isEqualTo(1);
    }

    @Test
    @DisplayName("the gauges' times: the oldest not booked, ready and on its way; none when there is none")
    void oldest() throws Exception {
        assertThat(transactions.oldest()).isEqualTo(new DeliveryRepository.Oldest(null, null, null));
        Order o = accepted();
        assertThat(transactions.oldest().bookingDue()).isEqualTo(((Timestamp) row(o).get("created_at")).toInstant());
        jdbc.update("UPDATE orders SET status = 'READY', ready_at = TIMESTAMPTZ '2027-01-02 03:00:00Z'");
        assertThat(transactions.oldest().readyForPickUp()).isEqualTo(Instant.parse("2027-01-02T03:00:00Z"));
        jdbc.update("UPDATE orders SET status = 'DELIVERING', picked_up_at = TIMESTAMPTZ '2027-01-02 04:00:00Z'");
        assertThat(transactions.oldest().onItsWay()).isEqualTo(Instant.parse("2027-01-02T04:00:00Z"));
        assertThat(transactions.oldest().readyForPickUp()).isNull();
    }
}
