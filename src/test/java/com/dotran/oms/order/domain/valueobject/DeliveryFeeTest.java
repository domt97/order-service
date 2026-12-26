package com.dotran.oms.order.domain.valueobject;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("DeliveryFee")
class DeliveryFeeTest {

    private static DeliveryFee fee(String amount, String currency) {
        return new DeliveryFee(new BigDecimal(amount), currency);
    }

    @Test
    @DisplayName("equal by value however it was written, and printed as a plain number")
    void byValue() {
        assertThat(fee("25000.0000", "VND")).isEqualTo(fee("2.5E+4", "VND")).isEqualTo(fee("25000", "VND"));
        assertThat(fee("3E+4", "VND").amount()).hasToString("30000");
        assertThat(fee("4", "USD").amount()).hasToString("4.00");
        assertThat(fee("25000", "VND")).isNotEqualTo(fee("25001", "VND"));
    }

    @Test
    @DisplayName("rounded HALF_UP to the currency's minor units (BR-ORD-04)")
    void rounded() {
        assertThat(fee("24999.5", "VND").amount()).hasToString("25000");
        assertThat(fee("1.005", "USD").amount()).hasToString("1.01");
    }

    @Test
    @DisplayName("negative, missing, or a currency without minor units: refused")
    void refused() {
        assertThatThrownBy(() -> fee("-1", "VND")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new DeliveryFee(null, "VND")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> fee("1", null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> fee("1", "XAU")).isInstanceOf(IllegalArgumentException.class);
        assertThat(fee("0", "VND").amount()).isZero();
    }
}
