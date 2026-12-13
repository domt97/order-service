package com.dotran.oms.order.application.service.order;

import com.dotran.oms.order.application.service.access.StoreAccessGuard;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.exception.NotFoundException;
import com.dotran.oms.order.application.command.order.ListStoreOrdersCmd;
import com.dotran.oms.order.application.dto.order.StoreOrderCursor;
import com.dotran.oms.order.application.dto.order.StoreOrderList;
import com.dotran.oms.order.application.dto.order.StoreOrderPage;
import com.dotran.oms.order.application.dto.order.StoreOrderView;
import com.dotran.oms.order.application.repository.StoreOrderViewRepository;
import com.dotran.oms.order.application.repository.TransactionTimeoutRepository;
import com.dotran.oms.order.domain.model.Order;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;

import static com.dotran.oms.order.application.service.order.StoreOrderFixtures.NOW;
import static com.dotran.oms.order.application.service.order.StoreOrderFixtures.awaiting;
import static com.dotran.oms.order.application.service.order.StoreOrderFixtures.ref;
import static com.dotran.oms.order.application.service.order.StoreOrderFixtures.view;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class StoreOrderQueryServiceTest {

    private final StoreOrderViewRepository views = mock(StoreOrderViewRepository.class);
    private final StoreAccessGuard guard = mock(StoreAccessGuard.class);
    private static final UserId ACTOR = UserId.of("kc-hoa");
    private final StoreOrderQueryService service = new StoreOrderQueryService(views,
            mock(TransactionTimeoutRepository.class), guard, Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    @DisplayName("reads pageSize + 1: a full extra row gives a cursor at the last returned row; fewer rows give none")
    void paging() {
        Order o = awaiting();
        List<StoreOrderView> three = IntStream.range(0, 3).mapToObj(i -> view(awaiting())).toList();
        when(views.list(eq(o.merchantId()), eq(o.storeId()), eq(StoreOrderList.PLACED), any(), eq(3)))
                .thenReturn(three);
        StoreOrderPage page = service.list(new ListStoreOrdersCmd(o.merchantId(), o.storeId(), StoreOrderList.PLACED,
                2, null, ACTOR));
        assertThat(page.items()).containsExactlyElementsOf(three.subList(0, 2));
        assertThat(page.next()).isEqualTo(new StoreOrderCursor(StoreOrderList.PLACED, three.get(1).acceptDueAt(),
                three.get(1).id()));
        assertThat(page.serverTime()).isEqualTo(NOW);

        StoreOrderCursor after = page.next();
        when(views.list(o.merchantId(), o.storeId(), StoreOrderList.PLACED, after, 3)).thenReturn(three.subList(2, 3));
        StoreOrderPage last = service.list(new ListStoreOrdersCmd(o.merchantId(), o.storeId(), StoreOrderList.PLACED,
                2, after, ACTOR));
        assertThat(last.items()).hasSize(1);
        assertThat(last.next()).isNull();
        verify(views).list(o.merchantId(), o.storeId(), StoreOrderList.PLACED, after, 3);
    }

    @Test
    @DisplayName("a cursor of another list, or a page size outside 1..50, is refused by the command")
    void command() {
        Order o = awaiting();
        StoreOrderCursor placed = new StoreOrderCursor(StoreOrderList.PLACED, NOW, o.id().getValue());
        assertThatThrownBy(() -> new ListStoreOrdersCmd(o.merchantId(), o.storeId(), StoreOrderList.ACCEPTED, 20,
                placed, ACTOR)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ListStoreOrdersCmd(o.merchantId(), o.storeId(), StoreOrderList.PLACED, 51,
                null, ACTOR)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ListStoreOrdersCmd(o.merchantId(), o.storeId(), StoreOrderList.PLACED, 0,
                null, ACTOR)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ListStoreOrdersCmd(o.merchantId(), o.storeId(), StoreOrderList.PLACED, 20,
                null, null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    @DisplayName("detail: an order the store cannot see is NotFoundException with a fixed message")
    void get() {
        Order o = awaiting();
        when(views.find(ref(o))).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.get(ref(o), ACTOR)).isInstanceOf(NotFoundException.class)
                .hasMessage("Order not found");
    }

    @Test
    @DisplayName("the caller may not act for the store: list and detail answer the guard's 404, and no view is read")
    void noAccess() {
        Order o = awaiting();
        org.mockito.Mockito.doThrow(new NotFoundException(StoreOrderQueryService.NOT_FOUND)).when(guard)
                .require(ACTOR, o.merchantId(), o.storeId());
        assertThatThrownBy(() -> service.list(new ListStoreOrdersCmd(o.merchantId(), o.storeId(),
                StoreOrderList.PLACED, 20, null, ACTOR))).isInstanceOf(NotFoundException.class)
                .hasMessage("Order not found");
        assertThatThrownBy(() -> service.get(ref(o), ACTOR)).isInstanceOf(NotFoundException.class)
                .hasMessage("Order not found");
        org.mockito.Mockito.verifyNoInteractions(views);
    }
}
