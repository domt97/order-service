package com.dotran.oms.order.infrastructure.job;

import com.dotran.oms.order.application.usecase.delivery.BookDeliveriesUseCase;
import com.dotran.oms.core.annotation.JobAdapter;
import com.dotran.oms.core.logging.MdcKeys;
import com.dotran.oms.core.logging.MdcScope;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;

import java.util.UUID;

/**
 * Every {@code app.delivery.job.delay} (5 s) after the previous run ended (fixedDelay: runs never overlap on one instance;
 * several instances split the due deliveries through SKIP LOCKED and the lease). The kill switch
 * {@code app.delivery.job.enabled=false} is applied in the service: runs still refresh the gauges but book nothing.
 */
@JobAdapter
@RequiredArgsConstructor
@Slf4j
public class DeliveryBookingJob {

    private final BookDeliveriesUseCase useCase;

    @Scheduled(fixedDelayString = "${app.delivery.job.delay:PT5S}", initialDelayString = "${app.delivery.job.delay:PT5S}")
    public void run() {
        try (MdcScope mdc = MdcScope.open()) {
            mdc.put(MdcKeys.REQUEST_ID, UUID.randomUUID());
            try {
                useCase.run();
            } catch (RuntimeException e) {
                // The service catches its own failures; this keeps the scheduler thread alive if one slips through.
                log.error("Delivery booking run failed: {}", e.getClass().getSimpleName());
            }
        }
    }
}
