package com.dotran.oms.order.infrastructure.job;

import com.dotran.oms.core.annotation.JobAdapter;
import com.dotran.oms.core.logging.MdcKeys;
import com.dotran.oms.core.logging.MdcScope;
import com.dotran.oms.order.application.usecase.delivery.PurgeDeliveryQuotesUseCase;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;

import java.util.UUID;

/**
 * Every {@code app.delivery-quotes.purge.delay} (1 h) after the previous run ended. Several instances split the rows
 * through SKIP LOCKED.
 */
@JobAdapter
@RequiredArgsConstructor
@Slf4j
public class DeliveryQuotePurgeJob {

    private final PurgeDeliveryQuotesUseCase useCase;

    @Scheduled(fixedDelayString = "${app.delivery-quotes.purge.delay:PT1H}",
            initialDelayString = "${app.delivery-quotes.purge.initial-delay:PT1M}")
    public void run() {
        try (MdcScope mdc = MdcScope.open()) {
            mdc.put(MdcKeys.REQUEST_ID, UUID.randomUUID());
            try {
                useCase.run();
            } catch (RuntimeException e) {
                // The service catches its own failures; this keeps the scheduler thread alive if one slips through.
                log.error("Delivery quote purge failed: {}", e.getClass().getSimpleName());
            }
        }
    }
}
