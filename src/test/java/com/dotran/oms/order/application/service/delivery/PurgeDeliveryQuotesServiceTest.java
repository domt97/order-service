package com.dotran.oms.order.application.service.delivery;

import com.dotran.oms.order.application.config.CheckoutProperties;
import com.dotran.oms.order.application.config.DeliveryQuoteProperties;
import com.dotran.oms.order.application.metrics.DeliveryQuoteMetrics;
import com.dotran.oms.order.support.MutableClock;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;

import java.time.Duration;

import static com.dotran.oms.order.support.Checkouts.NOW;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("PurgeDeliveryQuotesService")
class PurgeDeliveryQuotesServiceTest {

    private final DeliveryQuoteTransactions transactions = mock(DeliveryQuoteTransactions.class);
    private final DeliveryQuoteMetrics metrics = mock(DeliveryQuoteMetrics.class);
    private final MutableClock clock = new MutableClock(NOW);

    private PurgeDeliveryQuotesService service(Duration validFor, Duration staleAfter) {
        return new PurgeDeliveryQuotesService(transactions,
                new DeliveryQuoteProperties(null, null, null, null, validFor, null),
                new CheckoutProperties(staleAfter, null, null), metrics, clock);
    }

    @Test
    @DisplayName("older than 25 h today; the age follows valid-for and stale-after; batches until one is not full")
    void batches() {
        when(transactions.purge(NOW.minus(Duration.ofHours(25)), 500)).thenReturn(500, 500, 3);
        assertThat(service(null, null).run()).isEqualTo(1003);
        verify(transactions, times(3)).purge(any(), anyInt());
        verify(metrics, times(2)).purged(500);
        verify(metrics).purged(3);
        verify(metrics, never()).purgeFailed();

        service(Duration.ofHours(48), Duration.ofMinutes(5)).run();
        verify(transactions).purge(NOW.minus(Duration.ofHours(48)).minus(Duration.ofMinutes(55)), 500);
    }

    @Test
    @DisplayName("no batch starts after the 5 s run budget")
    void budget() {
        when(transactions.purge(any(), anyInt())).thenAnswer(call -> {
            clock.advance(Duration.ofSeconds(3));
            return 500;
        });
        assertThat(service(null, null).run()).isEqualTo(1000);
    }

    @Test
    @DisplayName("a failure ends the run, keeps the count and does not escape")
    void failure() {
        when(transactions.purge(any(), anyInt())).thenReturn(500).thenThrow(new DataAccessResourceFailureException("down"));
        assertThat(service(null, null).run()).isEqualTo(500);
        verify(transactions, times(2)).purge(any(), anyInt());
        verify(metrics).purgeFailed();
    }
}
