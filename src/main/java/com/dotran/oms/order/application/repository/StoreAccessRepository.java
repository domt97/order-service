package com.dotran.oms.order.application.repository;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.order.application.command.access.MemberSnapshotCmd;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * The local access projection ({@code store_access}, ADR 0008). Both methods need the caller's transaction: the row
 * locked by {@link #upsert} stays locked until commit, so {@link #stored} reads a row nobody can change meanwhile.
 */
public interface StoreAccessRepository {

    /**
     * Inserts the member, or replaces it only when the stored version is lower and the merchant and user are the same.
     *
     * @return true when the snapshot was written
     */
    boolean upsert(MemberSnapshotCmd snapshot, Instant appliedAt);

    /** What is stored for this member, compared with the given merchant and user; empty when there is no row. */
    Optional<StoredMember> stored(UUID memberId, MerchantId merchantId, UserId userId);

    /** Only a comparison and a version leave the adapter, never the stored ids. */
    record StoredMember(boolean sameMerchantAndUser, long version) {
    }
}
