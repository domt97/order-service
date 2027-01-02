package com.dotran.oms.order.application.service.delivery;

import com.dotran.oms.core.annotation.UseCase;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.order.application.command.delivery.ApplyDeliveryReportCmd;
import com.dotran.oms.order.application.config.StockSagaProperties;
import com.dotran.oms.order.application.event.StockCommandFactory;
import com.dotran.oms.order.application.metrics.DeliveryMetrics;
import com.dotran.oms.order.application.repository.DeliveryRepository;
import com.dotran.oms.order.application.repository.OrderRepository;
import com.dotran.oms.order.application.repository.OrderTransition;
import com.dotran.oms.order.application.repository.OutboxEventRepository;
import com.dotran.oms.order.application.repository.TransactionTimeoutRepository;
import com.dotran.oms.order.application.usecase.delivery.ApplyDeliveryReportUseCase;
import com.dotran.oms.order.domain.enums.DeliveryProblem;
import com.dotran.oms.order.domain.enums.DeliveryReportCheck;
import com.dotran.oms.order.domain.enums.DeliveryReportType;
import com.dotran.oms.order.domain.enums.OrderStatus;
import com.dotran.oms.order.domain.enums.StockState;
import com.dotran.oms.order.domain.model.Delivery;
import com.dotran.oms.order.domain.model.Order;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;

import static com.dotran.oms.order.application.service.delivery.DeliveryQuoteTransactions.LOCK_TIMEOUT;
import static com.dotran.oms.order.application.service.delivery.DeliveryQuoteTransactions.STATEMENT_TIMEOUT;
import static com.dotran.oms.order.application.service.delivery.DeliveryQuoteTransactions.TRANSACTION_TIMEOUT_SECONDS;

/**
 * What the partner reports, decided at once on the locked order, then its delivery (ADR 0007, <i>After ACCEPTED</i>). Nothing
 * is parked: of two reports, or a report and a store's action, the second one sees what the first one did. The first final
 * report counts. The reported cash is always kept, because a driver holds it.
 */
@UseCase
@RequiredArgsConstructor
@Slf4j
public class ApplyDeliveryReportService implements ApplyDeliveryReportUseCase {

    static final String PARTNER = "PARTNER";
    static final String DELIVERY_FAILED = "DELIVERY_FAILED";

    private final OrderRepository orders;
    private final DeliveryRepository deliveries;
    private final OutboxEventRepository outbox;
    private final StockCommandFactory commands;
    private final StockSagaProperties stock;
    private final TransactionTimeoutRepository timeouts;
    private final DeliveryMetrics metrics;
    private final Clock clock;

    @Override
    @Transactional(timeout = TRANSACTION_TIMEOUT_SECONDS)
    public void apply(ApplyDeliveryReportCmd cmd) {
        timeouts.applyLocal(LOCK_TIMEOUT, STATEMENT_TIMEOUT);
        Optional<MerchantId> merchant = deliveries.merchantOf(cmd.orderId());
        if (merchant.isEmpty()) {
            log.error("Report {} on an order that was never booked: orderId={}", cmd.type(), cmd.orderId().getValue());
            metrics.unknownReport();
            return;
        }
        Order order = orders.lock(cmd.orderId(), merchant.get())
                .orElseThrow(() -> new IllegalStateException("Delivery without its order: orderId="
                        + cmd.orderId().getValue()));
        Delivery delivery = deliveries.lock(cmd.orderId(), merchant.get())
                .orElseThrow(() -> new IllegalStateException("Delivery is gone: orderId=" + cmd.orderId().getValue()));
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS); // as Postgres stores it
        DeliveryReportCheck check = order.reportCheck(cmd.type());
        DeliveryProblem problem = null;
        switch (check) {
            case APPLY -> move(order, cmd, now);
            case REPEATED -> log.info("Report {} repeated: orderId={} status={}", cmd.type(), order.id().getValue(),
                    order.status());
            case LATE_PICK_UP -> write(OrderTransition.builder().toStatus(order.status()).toStock(order.stockState())
                    .pickedUpAt(now), order, now);
            case CONTRADICTING -> problem = DeliveryProblem.CONTRADICTING_REPORT;
            case AFTER_CANCEL -> problem = DeliveryProblem.REPORT_AFTER_CANCEL;
        }
        if (problem != null && delivery.problem() == null) {
            log.error("Report {} does not fit ({}): orderId={} merchantId={} status={}", cmd.type(), problem,
                    order.id().getValue(), order.merchantId().getValue(), order.status());
            metrics.problem(problem);
        } else if (problem != null) {
            log.info("Report {} does not fit either, {} is known: orderId={}", cmd.type(), delivery.problem(),
                    order.id().getValue());
        }
        cash(cmd.cashCollected(), delivery);
        // A report proves that the partner has the booking. Not on a cancelled order: its open cancel must go on.
        deliveries.reported(order.id(), order.merchantId(), order.status() != OrderStatus.CANCELLED, cmd.cashCollected(),
                problem, now);
    }

    private void move(Order order, ApplyDeliveryReportCmd cmd, Instant now) {
        OrderTransition.OrderTransitionBuilder t = OrderTransition.builder().reason(PARTNER + "_" + cmd.type().name());
        switch (cmd.type()) {
            case PICKED_UP -> t.toStatus(OrderStatus.DELIVERING).toStock(order.stockState()).pickedUpAt(now);
            case DELIVERED -> t.toStatus(OrderStatus.DELIVERED).toStock(order.stockState()).endedAt(now);
            // The goods are not put back by themselves: an owner or manager enters what comes back (BR-ORD-09). The daily
            // slot stays used: only a cancelled or rejected order frees it (BR-STO-07).
            case FAILED -> t.toStatus(OrderStatus.DELIVERY_FAILED).toStock(StockState.RELEASE_SENT).endedAt(now)
                    .stockDueAt(now.plus(stock.resendInitial())).releaseRestock(false).releaseReason(DELIVERY_FAILED);
        }
        write(t, order, now);
        if (cmd.type() == DeliveryReportType.FAILED) {
            outbox.saveAll(List.of(commands.release(order, false, DELIVERY_FAILED, now)));
        }
        log.info("Report {} applied: orderId={} merchantId={} storeId={} from={}", cmd.type(), order.id().getValue(),
                order.merchantId().getValue(), order.storeId().getValue(), order.status());
    }

    private void write(OrderTransition.OrderTransitionBuilder t, Order order, Instant now) {
        if (!orders.transition(t.orderId(order.id()).merchantId(order.merchantId()).checkoutId(order.checkoutId())
                .fromStatus(order.status()).fromStock(order.stockState()).now(now).actor(PARTNER).build())) {
            throw new IllegalStateException("Locked order left " + order.status() + ": orderId=" + order.id().getValue());
        }
    }

    private void cash(BigDecimal collected, Delivery delivery) {
        if (collected != null && delivery.cashCollected() == null && collected.compareTo(delivery.cashAmount()) != 0) {
            log.warn("The driver collected another amount than the order says: orderId={}", delivery.orderId().getValue());
            metrics.cashDiffers();
        }
    }
}
