package com.dotran.oms.order.domain.valueobject;

import com.dotran.oms.order.domain.enums.StoreRejectReason;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AcceptanceTest {

    private static final Instant ACCEPTED = Instant.parse("2026-11-26T10:00:00Z");

    @Test
    @DisplayName("snapshot: a missing, zero or negative preparation time is stored as none")
    void snapshot() {
        assertThat(Acceptance.snapshot(true, 15).preparationMinutes()).isEqualTo(15);
        assertThat(Acceptance.snapshot(true, null).preparationMinutes()).isNull();
        assertThat(Acceptance.snapshot(false, 0).preparationMinutes()).isNull();
        assertThat(Acceptance.snapshot(false, -5).preparationMinutes()).isNull();
        assertThat(Acceptance.manual()).isEqualTo(new Acceptance(false, null, null, null, null, null, null));
        assertThatThrownBy(() -> new Acceptance(false, 0, null, null, null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("promised ready = accepted + preparation time (BR-STO-08); none without a preparation time")
    void promisedReady() {
        assertThat(Acceptance.snapshot(true, 15).promisedReadyAt(ACCEPTED)).isEqualTo(ACCEPTED.plusSeconds(900));
        assertThat(Acceptance.snapshot(true, null).promisedReadyAt(ACCEPTED)).isNull();
    }

    @Test
    @DisplayName("staff codes: the four fixed codes by exact name; ACCEPT_TIMEOUT and unknown codes are refused")
    void staffCodes() {
        assertThat(StoreRejectReason.staffCode("OUT_OF_STOCK")).contains(StoreRejectReason.OUT_OF_STOCK);
        assertThat(StoreRejectReason.staffCode("TOO_BUSY")).contains(StoreRejectReason.TOO_BUSY);
        assertThat(StoreRejectReason.staffCode("STORE_CLOSING")).contains(StoreRejectReason.STORE_CLOSING);
        assertThat(StoreRejectReason.staffCode("OTHER")).contains(StoreRejectReason.OTHER);
        assertThat(StoreRejectReason.staffCode("ACCEPT_TIMEOUT")).isEmpty();
        assertThat(StoreRejectReason.staffCode("other")).isEmpty();
        assertThat(StoreRejectReason.staffCode(null)).isEmpty();
    }
}
