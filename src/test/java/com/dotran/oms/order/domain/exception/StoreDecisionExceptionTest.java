package com.dotran.oms.order.domain.exception;

import com.dotran.oms.order.domain.enums.PreparationCheck;
import com.dotran.oms.order.domain.enums.StoreDecisionCheck;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class StoreDecisionExceptionTest {

    @Test
    @DisplayName("each refusal has its API code; APPLY and ALREADY_DONE are not refusals")
    void codes() {
        assertThat(StoreDecisionException.accept(StoreDecisionCheck.WINDOW_CLOSED).getCode())
                .isEqualTo("ACCEPT_WINDOW_CLOSED");
        assertThat(StoreDecisionException.accept(StoreDecisionCheck.REJECTED_BY_STORE).getCode())
                .isEqualTo("ORDER_REJECTED");
        assertThat(StoreDecisionException.accept(StoreDecisionCheck.NOT_ALLOWED).getCode())
                .isEqualTo("ORDER_NOT_ACCEPTABLE");
        assertThat(StoreDecisionException.reject(StoreDecisionCheck.WINDOW_CLOSED).getCode())
                .isEqualTo("ACCEPT_WINDOW_CLOSED");
        assertThat(StoreDecisionException.reject(StoreDecisionCheck.ACCEPTED).getCode()).isEqualTo("ORDER_ACCEPTED");
        assertThat(StoreDecisionException.reject(StoreDecisionCheck.NOT_ALLOWED).getCode())
                .isEqualTo("ORDER_NOT_REJECTABLE");
        for (StoreDecisionCheck ok : new StoreDecisionCheck[]{StoreDecisionCheck.APPLY, StoreDecisionCheck.ALREADY_DONE}) {
            assertThatThrownBy(() -> StoreDecisionException.accept(ok)).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> StoreDecisionException.reject(ok)).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    @DisplayName("preparing and ready: one code per refusal")
    void preparation() {
        assertThat(StoreDecisionException.preparation(PreparationCheck.NOT_ACCEPTED).getCode()).isEqualTo("ORDER_NOT_ACCEPTED");
        assertThat(StoreDecisionException.preparation(PreparationCheck.REJECTED).getCode()).isEqualTo("ORDER_REJECTED");
        assertThat(StoreDecisionException.preparation(PreparationCheck.CANCELLED).getCode()).isEqualTo("ORDER_CANCELLED");
        for (PreparationCheck ok : new PreparationCheck[]{PreparationCheck.APPLY, PreparationCheck.ALREADY_DONE}) {
            assertThatThrownBy(() -> StoreDecisionException.preparation(ok)).isInstanceOf(IllegalArgumentException.class);
        }
    }
}
