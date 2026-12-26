package com.dotran.oms.order.application.repository;

import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.order.domain.valueobject.DeliveryFee;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** The delivery fees shown to customers, one row per (customer, store, fee). Call it inside a transaction. */
public interface DeliveryQuoteRepository {

    /**
     * Records that this customer was shown this fee for this store at {@code quotedAt} and returns the quote's id: the
     * same one while the fee is unchanged. A quote never gets older than it already is.
     */
    UUID shown(CustomerId customerId, MerchantId merchantId, StoreId storeId, DeliveryFee fee, Instant quotedAt);

    /** Those of {@code ids} that were shown to this customer. An id of another customer is left out, like an unknown one. */
    List<ShownQuote> findShown(CustomerId customerId, Set<UUID> ids);

    /** A fee this customer was shown, last at {@code quotedAt}. */
    record ShownQuote(UUID id, UUID merchantId, UUID storeId, DeliveryFee fee, Instant quotedAt) {
    }

    /** Deletes up to {@code limit} quotes last shown before {@code before}, skipping rows in use; returns how many. */
    int deleteShownBefore(Instant before, int limit);
}
