package com.dotran.oms.order.infrastructure.job;

import com.dotran.oms.core.annotation.JobAdapter;
import com.dotran.oms.core.logging.MdcKeys;
import com.dotran.oms.core.logging.MdcScope;
import com.dotran.oms.order.application.usecase.order.RejectOverdueOrdersUseCase;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;

import java.util.UUID;

/**
 * Every {@code app.acceptance.job.delay} (10 s) after the previous run ended (fixedDelay: runs never overlap on one
 * instance; several instances split the due orders through SKIP LOCKED). {@code app.acceptance.job.enabled=false} is the
 * kill switch, applied in the service: runs still refresh the overdue gauge but reject nothing, so orders past their
 * deadline keep their stock until it is turned back on and the overdue alert fires.
 */
@JobAdapter
@RequiredArgsConstructor
@Slf4j
public class AcceptDeadlineJob {

    private final RejectOverdueOrdersUseCase useCase;

    @Scheduled(fixedDelayString = "${app.acceptance.job.delay:PT10S}",
            initialDelayString = "${app.acceptance.job.delay:PT10S}")
    public void run() {
        try (MdcScope mdc = MdcScope.open()) {
            mdc.put(MdcKeys.REQUEST_ID, UUID.randomUUID());
            try {
                useCase.run();
            } catch (RuntimeException e) {
                // The service catches its own failures; this keeps the scheduler thread alive if one slips through.
                log.error("Accept-deadline run failed: {}", e.getClass().getSimpleName());
            }
        }
    }
}
