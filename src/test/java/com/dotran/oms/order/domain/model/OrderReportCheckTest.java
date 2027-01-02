package com.dotran.oms.order.domain.model;

import com.dotran.oms.order.domain.enums.DeliveryReportCheck;
import com.dotran.oms.order.domain.enums.DeliveryReportType;
import com.dotran.oms.order.domain.enums.OrderStatus;
import com.dotran.oms.order.domain.enums.StockState;
import com.dotran.oms.order.domain.enums.StoreRejectReason;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("What a delivery report does in each order status (BR-FUL-03)")
class OrderReportCheckTest {

    private static Order inStatus(OrderStatus status) {
        return OrderTest.seen(status, StockState.CONFIRMED, status == OrderStatus.REJECTED ? StoreRejectReason.TOO_BUSY : null);
    }

    @ParameterizedTest
    @CsvSource({
            "ACCEPTED,        APPLY,        APPLY,         APPLY",
            "PREPARING,       APPLY,        APPLY,         APPLY",
            "READY,           APPLY,        APPLY,         APPLY",
            "DELIVERING,      REPEATED,     APPLY,         APPLY",
            "DELIVERED,       LATE_PICK_UP, REPEATED,      CONTRADICTING",
            "COMPLETED,       LATE_PICK_UP, REPEATED,      CONTRADICTING",
            "DELIVERY_FAILED, LATE_PICK_UP, CONTRADICTING, REPEATED",
            "CANCELLED,       AFTER_CANCEL, AFTER_CANCEL,  AFTER_CANCEL"})
    void checks(OrderStatus status, DeliveryReportCheck pickedUp, DeliveryReportCheck delivered, DeliveryReportCheck failed) {
        Order o = inStatus(status);
        assertThat(o.reportCheck(DeliveryReportType.PICKED_UP)).isEqualTo(pickedUp);
        assertThat(o.reportCheck(DeliveryReportType.DELIVERED)).isEqualTo(delivered);
        assertThat(o.reportCheck(DeliveryReportType.FAILED)).isEqualTo(failed);
    }

    @Test
    @DisplayName("an order that was never accepted has no delivery: an error")
    void neverAccepted() {
        for (OrderStatus status : new OrderStatus[]{OrderStatus.PENDING, OrderStatus.PLACED, OrderStatus.REJECTED}) {
            assertThatThrownBy(() -> inStatus(status).reportCheck(DeliveryReportType.FAILED))
                    .isInstanceOf(IllegalStateException.class);
        }
    }
}
