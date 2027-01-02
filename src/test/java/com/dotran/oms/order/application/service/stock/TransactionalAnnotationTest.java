package com.dotran.oms.order.application.service.stock;

import com.dotran.oms.order.application.command.stock.StockReplyCmd;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Transactional;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Transaction boundaries the poll sizing and SKIP LOCKED depend on: the services make one transactional call each and
 * are never transactional themselves; the saga transactions are bounded.
 */
class TransactionalAnnotationTest {

    @Test
    @DisplayName("StockReplyService is not @Transactional; StockSagaTransactions.apply has timeout 10 s")
    void boundaries() throws Exception {
        assertThat(StockReplyService.class.getAnnotation(Transactional.class)).isNull();
        assertThat(Arrays.stream(StockReplyService.class.getDeclaredMethods())
                .map(m -> m.getAnnotation(Transactional.class))).allMatch(a -> a == null);
        Method apply = StockSagaTransactions.class.getMethod("apply", StockReplyCmd.class);
        assertThat(apply.getAnnotation(Transactional.class).timeout()).isEqualTo(10);
    }

    @Test
    @DisplayName("the job services are not @Transactional; expire/resend 10 s, defer writes and the gauge read 5 s")
    void jobBoundaries() throws Exception {
        for (Class<?> service : new Class<?>[]{ReserveTimeoutService.class, StockCommandResendService.class}) {
            assertThat(service.getAnnotation(Transactional.class)).as(service.getSimpleName()).isNull();
            assertThat(Arrays.stream(service.getDeclaredMethods()).map(m -> m.getAnnotation(Transactional.class)))
                    .as(service.getSimpleName()).allMatch(a -> a == null);
        }
        Class<?> t = StockSagaTransactions.class;
        assertThat(t.getMethod("expireOneDue", Set.class).getAnnotation(Transactional.class).timeout()).isEqualTo(10);
        assertThat(t.getMethod("resendDueBatch", Set.class).getAnnotation(Transactional.class).timeout())
                .isEqualTo(10);
        assertThat(t.getMethod("resendOne", StockSagaFailure.OrderRef.class).getAnnotation(Transactional.class)
                .timeout()).isEqualTo(10);
        assertThat(t.getMethod("deferReserve", StockSagaFailure.CheckoutRef.class)
                .getAnnotation(Transactional.class).timeout()).isEqualTo(5);
        assertThat(t.getMethod("deferStockCommand", StockSagaFailure.OrderRef.class)
                .getAnnotation(Transactional.class).timeout()).isEqualTo(5);
        Transactional gauge = t.getMethod("oldestPendingCreatedAt").getAnnotation(Transactional.class);
        assertThat(gauge.timeout()).isEqualTo(5);
        assertThat(gauge.readOnly()).isTrue();
    }

    @Test
    @DisplayName("delivery: the booking run is not @Transactional (no connection during the partner's call); its writes and a report 5 s")
    void deliveryBoundaries() throws Exception {
        Class<?> run = com.dotran.oms.order.application.service.delivery.BookDeliveriesService.class;
        assertThat(run.getAnnotation(Transactional.class)).isNull();
        assertThat(Arrays.stream(run.getDeclaredMethods()).map(m -> m.getAnnotation(Transactional.class)))
                .allMatch(a -> a == null);
        Class<?> writes = com.dotran.oms.order.application.service.delivery.DeliveryBookingTransactions.class;
        assertThat(Arrays.stream(writes.getDeclaredMethods()).filter(m -> java.lang.reflect.Modifier.isPublic(m.getModifiers())))
                .hasSize(6).allMatch(m -> m.getAnnotation(Transactional.class).timeout() == 5);
        assertThat(com.dotran.oms.order.application.service.delivery.ApplyDeliveryReportService.class
                .getMethod("apply", com.dotran.oms.order.application.command.delivery.ApplyDeliveryReportCmd.class)
                .getAnnotation(Transactional.class).timeout()).isEqualTo(5);
    }

    @Test
    @DisplayName("store and customer REST: reads read-only and writes 5 s; the shared reject needs the caller's transaction")
    void storeBoundaries() throws Exception {
        Class<?> query = com.dotran.oms.order.application.service.order.StoreOrderQueryService.class;
        Class<?> own = com.dotran.oms.order.application.service.order.CustomerOrderQueryService.class;
        for (Method m : new Method[]{
                own.getMethod("list", com.dotran.oms.order.application.command.order.ListCustomerOrdersCmd.class),
                own.getMethod("get", com.dotran.oms.core.domain.id.CustomerId.class, com.dotran.oms.core.domain.id.OrderId.class),
                query.getMethod("list", com.dotran.oms.order.application.command.order.ListStoreOrdersCmd.class),
                query.getMethod("get", com.dotran.oms.order.application.command.order.StoreOrderRef.class,
                        com.dotran.oms.core.domain.id.UserId.class)}) {
            assertThat(m.getAnnotation(Transactional.class).timeout()).as(m.getName()).isEqualTo(5);
            assertThat(m.getAnnotation(Transactional.class).readOnly()).as(m.getName()).isTrue();
        }
        assertThat(com.dotran.oms.order.application.service.order.CancelOrderService.class
                .getMethod("cancel", com.dotran.oms.order.application.command.order.CancelOrderCmd.class)
                .getAnnotation(Transactional.class).timeout()).isEqualTo(5);
        assertThat(com.dotran.oms.order.application.service.order.AcceptOrderService.class
                .getMethod("accept", com.dotran.oms.order.application.command.order.StoreOrderRef.class,
                        com.dotran.oms.core.domain.id.UserId.class)
                .getAnnotation(Transactional.class).timeout()).isEqualTo(5);
        assertThat(com.dotran.oms.order.application.service.order.RejectOrderService.class
                .getMethod("reject", com.dotran.oms.order.application.command.order.StoreOrderRef.class, String.class,
                        com.dotran.oms.core.domain.id.UserId.class)
                .getAnnotation(Transactional.class).timeout()).isEqualTo(5);
        assertThat(com.dotran.oms.order.application.service.order.AdvanceOrderService.class
                .getMethod("advance", com.dotran.oms.order.application.command.order.StoreOrderRef.class,
                        com.dotran.oms.order.domain.enums.PreparationStep.class, com.dotran.oms.core.domain.id.UserId.class)
                .getAnnotation(Transactional.class).timeout()).isEqualTo(5);
        Method reject = Arrays.stream(com.dotran.oms.order.application.service.order.OrderDecisionTransactions.class
                .getMethods()).filter(m -> m.getName().equals("reject")).findFirst().orElseThrow();
        assertThat(reject.getAnnotation(Transactional.class).propagation())
                .isEqualTo(org.springframework.transaction.annotation.Propagation.MANDATORY);
    }

    @Test
    @DisplayName("deadline job: the service is not @Transactional; one order per 10 s transaction; the gauge read read-only 5 s")
    void deadlineBoundaries() throws Exception {
        Class<?> service = com.dotran.oms.order.application.service.order.RejectOverdueOrdersService.class;
        assertThat(service.getAnnotation(Transactional.class)).isNull();
        assertThat(Arrays.stream(service.getDeclaredMethods()).map(m -> m.getAnnotation(Transactional.class)))
                .allMatch(a -> a == null);
        Class<?> t = com.dotran.oms.order.application.service.order.OrderDecisionTransactions.class;
        assertThat(t.getMethod("rejectOneOverdue", Set.class).getAnnotation(Transactional.class).timeout())
                .isEqualTo(10);
        Transactional gauge = t.getMethod("earliestAcceptDue").getAnnotation(Transactional.class);
        assertThat(gauge.timeout()).isEqualTo(5);
        assertThat(gauge.readOnly()).isTrue();
    }

    @Test
    @DisplayName("delivery quotes: no transaction around the calls to stores-service and the partner; 5 s per write and purge batch")
    void deliveryQuoteBoundaries() throws Exception {
        for (Class<?> service : new Class<?>[]{
                com.dotran.oms.order.application.service.delivery.QuoteDeliveryService.class,
                com.dotran.oms.order.application.service.delivery.PurgeDeliveryQuotesService.class}) {
            assertThat(service.getAnnotation(Transactional.class)).as(service.getSimpleName()).isNull();
            assertThat(Arrays.stream(service.getDeclaredMethods()).map(m -> m.getAnnotation(Transactional.class)))
                    .as(service.getSimpleName()).allMatch(a -> a == null);
        }
        Class<?> t = com.dotran.oms.order.application.service.delivery.DeliveryQuoteTransactions.class;
        for (String name : new String[]{"store", "purge"}) {
            Method method = Arrays.stream(t.getMethods()).filter(m -> m.getName().equals(name)).findFirst().orElseThrow();
            assertThat(method.getAnnotation(Transactional.class).timeout()).as(name).isEqualTo(5);
        }
    }
}
