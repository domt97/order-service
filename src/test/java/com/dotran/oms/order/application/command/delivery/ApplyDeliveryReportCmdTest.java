package com.dotran.oms.order.application.command.delivery;

import com.dotran.oms.core.domain.id.OrderId;
import com.dotran.oms.order.domain.enums.DeliveryReportType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ApplyDeliveryReportCmdTest {

    private static void report(DeliveryReportType type, String cash) {
        new ApplyDeliveryReportCmd(OrderId.of(UUID.randomUUID()), type, cash == null ? null : new BigDecimal(cash));
    }

    @Test
    @DisplayName("the collected cash belongs to DELIVERED, 0 or more, and to no other report")
    void cash() {
        assertThatCode(() -> report(DeliveryReportType.DELIVERED, "0")).doesNotThrowAnyException();
        assertThatCode(() -> report(DeliveryReportType.PICKED_UP, null)).doesNotThrowAnyException();
        assertThatCode(() -> report(DeliveryReportType.FAILED, null)).doesNotThrowAnyException();
        assertThatThrownBy(() -> report(DeliveryReportType.DELIVERED, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> report(DeliveryReportType.DELIVERED, "-1")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> report(DeliveryReportType.PICKED_UP, "1")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> report(DeliveryReportType.FAILED, "0")).isInstanceOf(IllegalArgumentException.class);
    }
}
