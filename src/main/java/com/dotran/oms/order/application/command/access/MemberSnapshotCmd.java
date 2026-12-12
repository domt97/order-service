package com.dotran.oms.order.application.command.access;

import com.dotran.oms.core.domain.id.EventId;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.order.application.service.access.InvalidMemberSnapshotException;
import com.dotran.oms.order.domain.enums.MemberRole;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * One membership snapshot from stores-service (contract {@code MerchantMemberChanged}). The constructor enforces the
 * snapshot's shape and throws {@link InvalidMemberSnapshotException} (field or rule only, never a value):
 * <ul>
 *   <li>ACTIVE: {@code allStores} exactly for the OWNER, then no store list; otherwise at most {@value #MAX_STORES}
 *   distinct stores (BR-MER-10); an empty list means no store access (BR-MER-07).</li>
 *   <li>REMOVED: no access at all. {@code allStores} and {@code storeIds} are ignored and stored as false and empty, so a
 *   revocation is never refused for its shape (it would otherwise go to the DLT and leave the access open).</li>
 * </ul>
 */
public record MemberSnapshotCmd(EventId eventId, MerchantId merchantId, UUID memberId, UserId userId, MemberRole role,
                                boolean active, boolean allStores, List<StoreId> storeIds, long version) {

    public static final int MAX_STORES = 100;

    public MemberSnapshotCmd {
        require(eventId != null, "eventId missing");
        require(merchantId != null, "merchantId missing");
        require(memberId != null, "memberId missing");
        require(userId != null, "userId missing");
        require(role != null, "role missing");
        require(version >= 0, "version negative");
        if (active) {
            require(storeIds != null, "storeIds missing");
            require(storeIds.stream().allMatch(Objects::nonNull), "storeIds: null entry");
            require(storeIds.size() <= MAX_STORES, "storeIds: more than " + MAX_STORES);
            require(new HashSet<>(storeIds).size() == storeIds.size(), "storeIds: duplicate entry");
            require(allStores == (role == MemberRole.OWNER), "allStores must be true exactly for an OWNER");
            require(!allStores || storeIds.isEmpty(), "storeIds must be empty when allStores");
            storeIds = List.copyOf(storeIds);
        } else {
            allStores = false;
            storeIds = List.of();
        }
    }

    private static void require(boolean condition, String rule) {
        if (!condition) {
            throw new InvalidMemberSnapshotException(rule);
        }
    }
}
