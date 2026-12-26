package com.dotran.oms.order.domain.valueobject;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OrderNumberTest {

    private static final LocalDate DAY = LocalDate.of(2026, 11, 21);

    @Test
    @DisplayName("{storeCode}-{yyMMdd}-{seq}: at least three digits, grows past 999")
    void format() {
        assertThat(OrderNumber.of("HCM01", DAY, 1)).isEqualTo("HCM01-261121-001");
        assertThat(OrderNumber.of("HCM01", DAY, 999)).isEqualTo("HCM01-261121-999");
        assertThat(OrderNumber.of("HCM01", DAY, 1000)).isEqualTo("HCM01-261121-1000");
    }

    @Test
    @DisplayName("store code must be [A-Z0-9_]{1,20} (BR-STO-01, D4)")
    void storeCode() {
        assertThat(OrderNumber.validStoreCode("A")).isTrue();
        assertThat(OrderNumber.validStoreCode("A".repeat(20))).isTrue();
        assertThat(OrderNumber.validStoreCode("A".repeat(21))).isFalse();
        assertThat(OrderNumber.validStoreCode("HN_Q1")).isTrue();
        assertThat(OrderNumber.of("HN_Q1", DAY, 7)).isEqualTo("HN_Q1-261121-007");
        // the longest number fits orders.order_number VARCHAR(40)
        assertThat(OrderNumber.of("_".repeat(20), DAY, Integer.MAX_VALUE)).hasSize(38);
        for (String bad : new String[]{"q-1", "Q-1", "hn_q1", "HN Q1", "HN.Q1", "\u00C0", "HN\n"}) {
            assertThat(OrderNumber.validStoreCode(bad)).as(bad).isFalse();
        }
        assertThat(OrderNumber.validStoreCode("")).isFalse();
        assertThat(OrderNumber.validStoreCode(null)).isFalse();
        assertThatThrownBy(() -> OrderNumber.of("q-1", DAY, 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> OrderNumber.of("A", DAY, 0)).isInstanceOf(IllegalArgumentException.class);
    }
}
