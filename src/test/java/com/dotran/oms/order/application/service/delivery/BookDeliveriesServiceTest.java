package com.dotran.oms.order.application.service.delivery;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.OrderId;
import com.dotran.oms.order.application.client.DeliveryPartnerClient;
import com.dotran.oms.order.application.client.DeliveryPartnerClient.Booked;
import com.dotran.oms.order.application.client.DeliveryPartnerClient.Booking;
import com.dotran.oms.order.application.client.DeliveryPartnerClient.Failed;
import com.dotran.oms.order.application.client.DeliveryPartnerClient.Refused;
import com.dotran.oms.order.application.config.DeliveryProperties;
import com.dotran.oms.order.application.metrics.DeliveryMetrics;
import com.dotran.oms.order.application.metrics.DeliveryMetrics.BookingResult;
import com.dotran.oms.order.application.metrics.SagaMetrics;
import com.dotran.oms.order.application.repository.DeliveryRepository;
import com.dotran.oms.order.application.repository.DeliveryRepository.Claim;
import com.dotran.oms.order.application.repository.DeliveryRepository.Oldest;
import com.dotran.oms.order.application.repository.TransactionTimeoutRepository;
import com.dotran.oms.order.application.usecase.delivery.BookDeliveriesUseCase.RunResult;
import com.dotran.oms.order.domain.enums.DeliveryState;
import com.dotran.oms.order.domain.valueobject.DeliverySnapshot;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.CannotGetJdbcConnectionException;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(OutputCaptureExtension.class)
class BookDeliveriesServiceTest {

    private static final Instant NOW = Instant.parse("2027-01-02T03:00:00Z");

    private final DeliveryBookingTransactions transactions = mock(DeliveryBookingTransactions.class);
    private final DeliveryPartnerClient partner = mock(DeliveryPartnerClient.class);
    private final DeliveryMetrics metrics = mock(DeliveryMetrics.class);
    private final SagaMetrics jobs = mock(SagaMetrics.class);
    private final MovingClock clock = new MovingClock();

    private static final class MovingClock extends Clock {
        private Instant now = NOW;

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    private BookDeliveriesService service(DeliveryProperties properties) {
        return new BookDeliveriesService(transactions, partner, properties, metrics, jobs, clock);
    }

    private BookDeliveriesService service() {
        return service(DeliveryProperties.defaults());
    }

    private static Claim claim(int attempts) {
        OrderId id = OrderId.of(UUID.randomUUID());
        return new Claim(id, MerchantId.of(UUID.randomUUID()), DeliveryState.BOOK_DUE, attempts, new Booking(id,
                "HCM01-270102-001", new DeliverySnapshot("Lan", "0901234567", "81 Zed Street", null, null, null, "HCM",
                null, "VN"), new BigDecimal("57000"), "VND"));
    }

    @BeforeEach
    void defaults() {
        when(transactions.oldest()).thenReturn(new Oldest(null, null, null));
        when(transactions.claim()).thenReturn(Optional.empty());
        when(transactions.booked(any(), any())).thenReturn(true);
        when(transactions.refused(any())).thenReturn(true);
        when(transactions.retry(any())).thenReturn(true);
        when(partner.configured()).thenReturn(true);
    }

    @Test
    @DisplayName("switched off, or no partner: the gauges are refreshed, nothing is claimed, no clean run is counted")
    void off() {
        DeliveryProperties off = new DeliveryProperties(null, null, null, null,
                new DeliveryProperties.Job(null, false, null, null));
        assertThat(service(off).run()).isEqualTo(RunResult.DISABLED);
        when(partner.configured()).thenReturn(false);
        assertThat(service().run()).isEqualTo(RunResult.DISABLED);
        verify(metrics, times(2)).oldest(any());
        verify(transactions, never()).claim();
        verify(transactions, never()).addMissing(anyInt());
        verifyNoInteractions(jobs);
    }

    @Test
    @DisplayName("one after the other until nothing is due; each answer goes to its own claim")
    void answers() {
        Claim a = claim(1);
        Claim b = claim(1);
        Claim c = claim(2);
        when(transactions.claim()).thenReturn(Optional.of(a), Optional.of(b), Optional.of(c), Optional.empty());
        when(partner.book(eq(a.booking()), any())).thenReturn(new Booked("R1"));
        when(partner.book(eq(b.booking()), any())).thenReturn(new Refused("no"));
        when(partner.book(eq(c.booking()), any())).thenReturn(new Failed("down"));
        assertThat(service().run()).isEqualTo(RunResult.CLEAN);
        verify(transactions).booked(a, "R1");
        verify(transactions).refused(b);
        verify(transactions).retry(c);
        verify(partner).book(a.booking(), Duration.ofSeconds(10));
        verify(metrics).booking(BookingResult.BOOKED);
        verify(metrics).booking(BookingResult.REFUSED);
        verify(metrics).booking(BookingResult.FAILED);
        verify(metrics, never()).bookingStuck();
        verify(jobs).jobRunClean(BookDeliveriesService.JOB);
    }

    @Test
    @DisplayName("from the third failed attempt an ERROR and a count; a partner that throws is a failure, and no address is logged")
    void stuck(CapturedOutput output) {
        Claim third = claim(3);
        when(transactions.claim()).thenReturn(Optional.of(third), Optional.empty());
        when(partner.book(any(), any())).thenThrow(new IllegalStateException("could not send 81 Zed Street"));
        assertThat(service().run()).isEqualTo(RunResult.CLEAN);
        verify(transactions).retry(third);
        verify(metrics).bookingStuck();
        assertThat(output.getAll()).contains("Delivery still not booked (IllegalStateException)")
                .doesNotContain("Zed", "0901234567", "Lan");
    }

    @Test
    @DisplayName("an answer that comes too late is counted but is no ERROR")
    void late(CapturedOutput output) {
        when(transactions.claim()).thenReturn(Optional.of(claim(3)), Optional.empty());
        when(partner.book(any(), any())).thenReturn(new Failed("down"));
        when(transactions.retry(any())).thenReturn(false);
        service().run();
        verify(metrics, never()).bookingStuck();
        assertThat(output.getAll()).contains("came too late").doesNotContain("ERROR");
    }

    @Test
    @DisplayName("a partner number the column cannot hold is left out; the booking counts")
    void longPartnerRef() {
        Claim a = claim(1);
        Claim b = claim(1);
        when(transactions.claim()).thenReturn(Optional.of(a), Optional.of(b), Optional.empty());
        when(partner.book(eq(a.booking()), any())).thenReturn(new Booked("x".repeat(100)));
        when(partner.book(eq(b.booking()), any())).thenReturn(new Booked("x".repeat(101)));
        service().run();
        verify(transactions).booked(a, "x".repeat(100));
        verify(transactions).booked(b, null);
    }

    @Test
    @DisplayName("no further call once the budget is used up")
    void budget() {
        when(transactions.claim()).thenAnswer(i -> Optional.of(claim(1)));
        when(partner.book(any(), any())).thenAnswer(i -> {
            clock.now = clock.now.plusSeconds(3);
            return new Booked(null);
        });
        assertThat(service().run()).isEqualTo(RunResult.CLEAN);
        verify(partner, times(2)).book(any(), any());
    }

    @Test
    @DisplayName("an answer that cannot be stored: counted, and the next delivery is booked; without a database the run ends")
    void notStored() {
        Claim a = claim(1);
        Claim b = claim(1);
        when(transactions.claim()).thenReturn(Optional.of(a), Optional.of(b), Optional.empty());
        when(partner.book(any(), any())).thenReturn(new Booked("R"));
        when(transactions.booked(eq(a), any())).thenThrow(new DataIntegrityViolationException("x"));
        assertThat(service().run()).isEqualTo(RunResult.CLEAN);
        verify(transactions).booked(b, "R");
        verify(jobs).jobFailure(eq(BookDeliveriesService.JOB), any());

        when(transactions.claim()).thenReturn(Optional.of(a), Optional.of(b));
        when(transactions.booked(eq(a), any())).thenThrow(new CannotGetJdbcConnectionException("down"));
        assertThat(service().run()).isEqualTo(RunResult.ABORTED);
        verify(transactions, times(1)).booked(b, "R");
        verify(jobs).jobAborted(BookDeliveriesService.JOB);
    }

    @Test
    @DisplayName("orders without a delivery: looked for once a minute, at once again after a full batch; a failure stops no booking")
    void missing() {
        BookDeliveriesService service = service();
        when(transactions.addMissing(anyInt())).thenReturn(50, 2, 0);
        service.run();
        service.run();
        service.run();
        verify(transactions, times(2)).addMissing(50);
        verify(metrics).addedLate(50);
        verify(metrics).addedLate(2);

        clock.now = clock.now.plusSeconds(60);
        when(transactions.addMissing(anyInt())).thenThrow(new DataIntegrityViolationException("x"));
        Claim a = claim(1);
        when(transactions.claim()).thenReturn(Optional.of(a), Optional.empty());
        when(partner.book(any(), any())).thenReturn(new Booked("R"));
        assertThat(service.run()).isEqualTo(RunResult.CLEAN);
        verify(transactions).booked(a, "R");
    }

    @Test
    @DisplayName("the pause after a failure: 30 s, doubling, at most 10 minutes, for any number of attempts")
    void delay() {
        DeliveryBookingTransactions real = new DeliveryBookingTransactions(mock(DeliveryRepository.class),
                mock(TransactionTimeoutRepository.class), DeliveryProperties.defaults(), clock);
        assertThat(real.delay(1)).isEqualTo(Duration.ofSeconds(30));
        assertThat(real.delay(2)).isEqualTo(Duration.ofSeconds(60));
        assertThat(real.delay(5)).isEqualTo(Duration.ofSeconds(480));
        assertThat(real.delay(6)).isEqualTo(Duration.ofMinutes(10));
        assertThat(real.delay(Integer.MAX_VALUE)).isEqualTo(Duration.ofMinutes(10));
    }
}
