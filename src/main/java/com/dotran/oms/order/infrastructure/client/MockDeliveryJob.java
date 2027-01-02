package com.dotran.oms.order.infrastructure.client;

import com.dotran.oms.core.domain.id.OrderId;
import com.dotran.oms.core.logging.MdcKeys;
import com.dotran.oms.core.logging.MdcScope;
import com.dotran.oms.order.application.command.delivery.ApplyDeliveryReportCmd;
import com.dotran.oms.order.application.support.DbFailures;
import com.dotran.oms.order.application.usecase.delivery.ApplyDeliveryReportUseCase;
import com.dotran.oms.order.domain.enums.DeliveryReportType;
import com.dotran.oms.order.infrastructure.client.MockDeliveryProperties.Outcome;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * What the mock partner reports (BR-FUL-01), only with the profile {@code mock-delivery}: booked orders are picked up and
 * delivered some time after the store said "ready". It reads the times from the orders, so it needs no memory of its own, and
 * calls the same use case a real partner's callback will call. System-wide by design, no more than 50 orders per step and run.
 */
@RequiredArgsConstructor
@Slf4j
public class MockDeliveryJob {

    private static final String TO_PICK_UP = """
            SELECT o.id, d.cash_amount FROM deliveries d JOIN orders o ON o.id = d.order_id
            WHERE d.state = 'BOOKED' AND o.status IN ('ACCEPTED', 'PREPARING', 'READY')
              AND (o.ready_at <= :ready OR o.accepted_at <= CAST(:accepted AS timestamptz))
            ORDER BY o.accepted_at LIMIT 50
            """;
    private static final String TO_DELIVER = """
            SELECT o.id, d.cash_amount FROM deliveries d JOIN orders o ON o.id = d.order_id
            WHERE d.state = 'BOOKED' AND o.status = 'DELIVERING' AND o.picked_up_at <= :pickedUp
            ORDER BY o.picked_up_at LIMIT 50
            """;

    private final NamedParameterJdbcTemplate jdbc;
    private final ApplyDeliveryReportUseCase reports;
    private final MockDeliveryProperties properties;
    private final Clock clock;

    @Scheduled(fixedDelayString = "${app.delivery-partner.mock.job-delay:PT5S}",
            initialDelayString = "${app.delivery-partner.mock.job-delay:PT5S}")
    public void run() {
        if (!properties.available()) {
            return;
        }
        try {
            Instant now = clock.instant();
            List<ApplyDeliveryReportCmd> due = new ArrayList<>(due(TO_PICK_UP, new MapSqlParameterSource()
                    .addValue("ready", before(now, properties.pickUpAfter()))
                    .addValue("accepted", before(now, properties.pickUpWithoutReady())),
                    properties.outcome() == Outcome.FAILED_BEFORE_PICK_UP ? DeliveryReportType.FAILED
                            : DeliveryReportType.PICKED_UP));
            due.addAll(due(TO_DELIVER, new MapSqlParameterSource("pickedUp", before(now, properties.deliverAfter())),
                    properties.outcome() == Outcome.DELIVERED ? DeliveryReportType.DELIVERED : DeliveryReportType.FAILED));
            due.forEach(this::report);
        } catch (RuntimeException e) {
            log.error("Mock delivery run failed: cause={}", DbFailures.describe(e));
        }
    }

    private List<ApplyDeliveryReportCmd> due(String sql, MapSqlParameterSource params, DeliveryReportType type) {
        return jdbc.query(sql, params, (rs, i) -> {
            BigDecimal cash = type == DeliveryReportType.DELIVERED ? rs.getBigDecimal("cash_amount") : null;
            return new ApplyDeliveryReportCmd(OrderId.of(rs.getObject("id", UUID.class)), type, cash);
        });
    }

    private void report(ApplyDeliveryReportCmd cmd) {
        try (MdcScope mdc = MdcScope.open()) {
            mdc.put(MdcKeys.REQUEST_ID, UUID.randomUUID()); // one per report, as a partner's callback would have
            try {
                reports.apply(cmd);
            } catch (RuntimeException e) {
                // Still due: reported again in the next run.
                log.error("Mock delivery report {} failed: orderId={} cause={}", cmd.type(), cmd.orderId().getValue(),
                        DbFailures.describe(e));
            }
        }
    }

    private static OffsetDateTime before(Instant now, Duration time) {
        return time == null ? null : now.minus(time).atOffset(ZoneOffset.UTC);
    }
}
