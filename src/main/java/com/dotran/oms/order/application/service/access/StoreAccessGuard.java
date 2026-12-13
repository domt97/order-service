package com.dotran.oms.order.application.service.access;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.exception.NotFoundException;
import com.dotran.oms.order.application.metrics.StoreAccessMetrics;
import com.dotran.oms.order.application.repository.StoreAccessRepository;
import com.dotran.oms.order.application.service.order.StoreOrderQueryService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Objects;

/**
 * Who may act for a store's orders (ADR 0008, BR-USR-03, BR-USR-06, T6): the caller's {@code store_access} row for the
 * merchant is active and covers the store (all stores for the OWNER, the listed ones for a MANAGER or STAFF). Every
 * role may read, accept and reject. A refusal is the same 404 as a missing order, so it never says whether the order
 * exists. Runs inside the use case's transaction, before any order row is locked, and reads without a row lock: a
 * {@code FOR SHARE} would make the projection's consumer wait behind staff polling. Revocation is eventual (U5). The
 * merchant's status is not checked (order-service has none; open question Q35).
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class StoreAccessGuard {

    private final StoreAccessRepository access;
    private final StoreAccessMetrics metrics;

    public void require(UserId user, MerchantId merchantId, StoreId storeId) {
        Objects.requireNonNull(user, "user");
        if (!access.mayAct(user, merchantId, storeId)) {
            metrics.denied();
            log.info("Store access refused: merchantId={} storeId={}", merchantId.getValue(), storeId.getValue());
            throw new NotFoundException(StoreOrderQueryService.NOT_FOUND);
        }
    }
}
