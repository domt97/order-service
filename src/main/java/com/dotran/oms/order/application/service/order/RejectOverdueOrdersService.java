package com.dotran.oms.order.application.service.order;

import com.dotran.oms.core.annotation.UseCase;
import com.dotran.oms.order.application.config.AcceptanceProperties;
import com.dotran.oms.order.application.metrics.SagaMetrics;
import com.dotran.oms.order.application.metrics.SagaMetrics.FailureKind;
import com.dotran.oms.order.application.support.DbFailures;
import com.dotran.oms.order.application.usecase.order.RejectOverdueOrdersUseCase;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.time.Clock;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * The deadline job's run. Not {@code @Transactional}: first the gauge read (also while the job is switched off, so the
 * overdue alert still sees orders that keep their stock), then one
 * {@link OrderDecisionTransactions#rejectOneOverdue} call per order, up to {@code batchSize} per run, the run budget
 * checked before each call. A failing order is counted and excluded for the rest of the run, but not deferred (unlike
 * the saga jobs): moving its deadline would reopen the accept window, so it stays due and is tried again next run. A
 * connection failure or a failure that names no order stops the run. No startup grace (decision Q-G): an order whose
 * Confirmed reply is still queued is CONFIRM_SENT, which this job never touches.
 */
@UseCase
@RequiredArgsConstructor
@Slf4j
public class RejectOverdueOrdersService implements RejectOverdueOrdersUseCase {

    static final String JOB = "accept-deadline";

    private final OrderDecisionTransactions transactions;
    private final AcceptanceProperties properties;
    private final SagaMetrics metrics;
    private final Clock clock;

    @Override
    public RunResult run() {
        try {
            metrics.earliestAcceptDue(transactions.earliestAcceptDue().orElse(null));
        } catch (RuntimeException e) {
            return abort(e);
        }
        if (!properties.job().enabled()) {
            // The kill switch stops the rejects only: the gauge above keeps showing the orders that now keep their stock.
            return RunResult.DISABLED;
        }
        Instant deadline = clock.instant().plus(properties.job().runBudget());
        Set<UUID> excluded = new HashSet<>();
        for (int i = 0; i < properties.job().batchSize() && clock.instant().isBefore(deadline); i++) {
            try {
                if (!transactions.rejectOneOverdue(Set.copyOf(excluded))) {
                    break;
                }
            } catch (OverdueRejectFailure failure) {
                if (DbFailures.isConnectionFailure(failure)) {
                    return abort(failure);
                }
                FailureKind kind = DbFailures.kind(failure);
                log.error("Overdue reject failed ({}): orderId={} merchantId={} cause={}", kind,
                        failure.orderId().getValue(), failure.merchantId().getValue(),
                        DbFailures.describe(failure.getCause()));
                metrics.jobFailure(JOB, kind);
                excluded.add(failure.orderId().getValue());
            } catch (RuntimeException e) {
                return abort(e);
            }
        }
        metrics.jobRunClean(JOB);
        return RunResult.CLEAN;
    }

    private RunResult abort(RuntimeException e) {
        log.error("Accept-deadline run stopped: cause={}", DbFailures.describe(e));
        metrics.jobAborted(JOB);
        return RunResult.ABORTED;
    }
}
