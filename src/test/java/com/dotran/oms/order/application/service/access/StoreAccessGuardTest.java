package com.dotran.oms.order.application.service.access;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.exception.NotFoundException;
import com.dotran.oms.order.application.metrics.StoreAccessMetrics;
import com.dotran.oms.order.application.repository.StoreAccessRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@DisplayName("StoreAccessGuard")
class StoreAccessGuardTest {

    private static final UserId HOA = UserId.of("kc-hoa");
    private static final MerchantId M = MerchantId.of(UUID.randomUUID());
    private static final StoreId S = StoreId.of(UUID.randomUUID());

    private final StoreAccessRepository access = mock(StoreAccessRepository.class);
    private final StoreAccessMetrics metrics = mock(StoreAccessMetrics.class);
    private final StoreAccessGuard guard = new StoreAccessGuard(access, metrics);

    @Test
    @DisplayName("access covers the store: passes, asks exactly (user, path merchant, path store), nothing counted")
    void allowed() {
        when(access.mayAct(HOA, M, S)).thenReturn(true);
        assertThatCode(() -> guard.require(HOA, M, S)).doesNotThrowAnyException();
        verify(access).mayAct(HOA, M, S);
        verify(metrics, never()).denied();
    }

    @Test
    @DisplayName("no access: the same 404 as a missing order (\"Order not found\"), counted once")
    void refused() {
        when(access.mayAct(HOA, M, S)).thenReturn(false);
        assertThatThrownBy(() -> guard.require(HOA, M, S)).isInstanceOf(NotFoundException.class)
                .hasMessage("Order not found");
        verify(metrics).denied();
    }

    @Test
    @DisplayName("no user: refused before any read")
    void noUser() {
        assertThatThrownBy(() -> guard.require(null, M, S)).isInstanceOf(NullPointerException.class);
        verifyNoInteractions(access, metrics);
    }
}
