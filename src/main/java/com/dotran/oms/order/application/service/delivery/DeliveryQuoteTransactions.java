package com.dotran.oms.order.application.service.delivery;

import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.order.application.repository.DeliveryQuoteRepository;
import com.dotran.oms.order.application.repository.TransactionTimeoutRepository;
import com.dotran.oms.order.domain.valueobject.DeliveryFee;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** The writes of the delivery quotes, in their own bean so the proxy applies {@code @Transactional}. */
@Service
@RequiredArgsConstructor
public class DeliveryQuoteTransactions {

    static final Duration LOCK_TIMEOUT = Duration.ofSeconds(2);
    static final Duration STATEMENT_TIMEOUT = Duration.ofSeconds(3);
    static final int TRANSACTION_TIMEOUT_SECONDS = 5;

    private final DeliveryQuoteRepository quotes;
    private final TransactionTimeoutRepository transactionTimeoutRepository;

    /** Records the fees shown; the quote id per store. In store order, so two requests of one customer never deadlock. */
    @Transactional(timeout = TRANSACTION_TIMEOUT_SECONDS)
    public Map<UUID, UUID> store(CustomerId customerId, List<ShownFee> fees, Instant now) {
        transactionTimeoutRepository.applyLocal(LOCK_TIMEOUT, STATEMENT_TIMEOUT);
        Map<UUID, UUID> quoteIds = new HashMap<>();
        fees.stream().sorted(Comparator.comparing(ShownFee::storeId)).forEach(f -> quoteIds.put(f.storeId(),
                quotes.shown(customerId, MerchantId.of(f.merchantId()), StoreId.of(f.storeId()), f.fee(), now)));
        return quoteIds;
    }

    /** One batch of the purge. */
    @Transactional(timeout = TRANSACTION_TIMEOUT_SECONDS)
    public int purge(Instant before, int limit) {
        transactionTimeoutRepository.applyLocal(LOCK_TIMEOUT, STATEMENT_TIMEOUT);
        return quotes.deleteShownBefore(before, limit);
    }

    public record ShownFee(UUID merchantId, UUID storeId, DeliveryFee fee) {
    }
}
