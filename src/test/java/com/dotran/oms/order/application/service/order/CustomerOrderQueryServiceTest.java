package com.dotran.oms.order.application.service.order;

import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.core.domain.id.OrderId;
import com.dotran.oms.core.exception.NotFoundException;
import com.dotran.oms.order.application.command.order.ListCustomerOrdersCmd;
import com.dotran.oms.order.application.dto.order.CustomerOrderCursor;
import com.dotran.oms.order.application.dto.order.CustomerOrderPage;
import com.dotran.oms.order.application.dto.order.CustomerOrderView;
import com.dotran.oms.order.application.repository.CustomerOrderViewRepository;
import com.dotran.oms.order.application.repository.TransactionTimeoutRepository;
import com.dotran.oms.order.domain.enums.OrderStatus;
import com.dotran.oms.order.domain.valueobject.DeliverySnapshot;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;

import static com.dotran.oms.order.application.service.order.OrderDecisionTransactions.LOCK_TIMEOUT;
import static com.dotran.oms.order.application.service.order.OrderDecisionTransactions.STATEMENT_TIMEOUT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CustomerOrderQueryServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-26T10:00:00Z");
    private static final CustomerId LAN = CustomerId.of(UUID.randomUUID());

    private final CustomerOrderViewRepository views = mock(CustomerOrderViewRepository.class);
    private final TransactionTimeoutRepository timeouts = mock(TransactionTimeoutRepository.class);
    private final CustomerOrderQueryService service = new CustomerOrderQueryService(views, timeouts,
            Clock.fixed(NOW, ZoneOffset.UTC));

    private static CustomerOrderView view(int minutesAgo, BigDecimal fee) {
        return new CustomerOrderView(UUID.randomUUID(), LAN.getValue(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), "Ben Thanh", "HCM01-261126-001", OrderStatus.PLACED, null,
                NOW.minusSeconds(60L * minutesAgo), null, null, null, null, null, null, null, "VND", new BigDecimal("32000"), fee,
                new DeliverySnapshot("Lan", "0901234567", "81 Zed Street", null, null, null, "HCM", null, "VN"),
                List.of(new CustomerOrderView.Line("TS-M", "Tee", "M", 1, new BigDecimal("32000"),
                        new BigDecimal("32000"), "ring the bell")));
    }

    @Test
    @DisplayName("reads pageSize + 1: an extra row gives a cursor at the last returned row; fewer rows give none")
    void paging() {
        List<CustomerOrderView> three = IntStream.range(0, 3).mapToObj(i -> view(i, null)).toList();
        when(views.list(LAN, null, 3)).thenReturn(three);
        CustomerOrderPage page = service.list(new ListCustomerOrdersCmd(LAN, 2, null));
        assertThat(page.customerId()).isEqualTo(LAN);
        assertThat(page.items()).containsExactlyElementsOf(three.subList(0, 2));
        assertThat(page.next()).isEqualTo(new CustomerOrderCursor(three.get(1).placedAt(), three.get(1).id()));
        assertThat(page.serverTime()).isEqualTo(NOW);

        when(views.list(LAN, page.next(), 3)).thenReturn(three.subList(2, 3));
        CustomerOrderPage last = service.list(new ListCustomerOrdersCmd(LAN, 2, page.next()));
        assertThat(last.items()).hasSize(1);
        assertThat(last.next()).isNull();
    }

    @Test
    @DisplayName("a page size outside 1..20 or no customer is refused by the command")
    void command() {
        assertThatThrownBy(() -> new ListCustomerOrdersCmd(LAN, 0, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ListCustomerOrdersCmd(LAN, 21, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ListCustomerOrdersCmd(null, 10, null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    @DisplayName("one order: with the short timeouts; none of the customer's is NotFoundException with a fixed message")
    void get() {
        OrderId id = OrderId.of(UUID.randomUUID());
        when(views.find(LAN, id)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.get(LAN, id)).isInstanceOf(NotFoundException.class).hasMessage("Order not found");
        verify(timeouts).applyLocal(LOCK_TIMEOUT, STATEMENT_TIMEOUT);
    }

    @Test
    @DisplayName("total = items + delivery, null without a stored fee; toString shows no address, phone, name or note")
    void view() {
        assertThat(view(0, new BigDecimal("25000")).total()).isEqualByComparingTo("57000");
        assertThat(view(0, null).total()).isNull();
        assertThat(view(0, null).toString()).contains("note=[redacted]")
                .doesNotContain("0901234567", "Zed", "recipientName", "bell");
    }
}
