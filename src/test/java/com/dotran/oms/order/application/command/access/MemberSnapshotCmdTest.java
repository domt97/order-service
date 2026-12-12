package com.dotran.oms.order.application.command.access;

import com.dotran.oms.core.domain.id.EventId;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.order.application.service.access.InvalidMemberSnapshotException;
import com.dotran.oms.order.domain.enums.MemberRole;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("MemberSnapshotCmd")
class MemberSnapshotCmdTest {

    private static final StoreId S1 = StoreId.of(UUID.randomUUID());
    private static final StoreId S2 = StoreId.of(UUID.randomUUID());

    static MemberSnapshotCmd cmd(MemberRole role, boolean active, boolean allStores, List<StoreId> stores, long version) {
        return new MemberSnapshotCmd(EventId.of(UUID.randomUUID()), MerchantId.of(UUID.randomUUID()), UUID.randomUUID(),
                UserId.of("kc-user-1"), role, active, allStores, stores, version);
    }

    private static void invalid(Runnable build, String rule) {
        assertThatThrownBy(build::run).isInstanceOf(InvalidMemberSnapshotException.class).hasMessageContaining(rule)
                .message().doesNotContain("kc-user-1");
    }

    @Test
    @DisplayName("ACTIVE: OWNER with all stores; MANAGER and STAFF with their stores, or none (no store access)")
    void activeShapes() {
        assertThat(cmd(MemberRole.OWNER, true, true, List.of(), 0).allStores()).isTrue();
        assertThat(cmd(MemberRole.MANAGER, true, false, List.of(S1, S2), 3).storeIds()).containsExactly(S1, S2);
        assertThat(cmd(MemberRole.STAFF, true, false, List.of(), 1).storeIds()).isEmpty();
        List<StoreId> hundred = IntStream.range(0, 100).mapToObj(i -> StoreId.of(UUID.randomUUID())).toList();
        assertThat(cmd(MemberRole.STAFF, true, false, hundred, 1).storeIds()).hasSize(100);
    }

    @Test
    @DisplayName("ACTIVE: every cross-field rule is enforced, naming the rule and never the user id")
    void activeRules() {
        invalid(() -> cmd(MemberRole.OWNER, true, false, List.of(), 0), "allStores");
        invalid(() -> cmd(MemberRole.MANAGER, true, true, List.of(), 0), "allStores");
        invalid(() -> cmd(MemberRole.STAFF, true, true, List.of(), 0), "allStores");
        invalid(() -> cmd(MemberRole.OWNER, true, true, List.of(S1), 0), "storeIds must be empty");
        invalid(() -> cmd(MemberRole.STAFF, true, false, List.of(S1, S1), 0), "duplicate");
        invalid(() -> cmd(MemberRole.STAFF, true, false, new ArrayList<>(Arrays.asList(S1, null)), 0), "null entry");
        invalid(() -> cmd(MemberRole.STAFF, true, false, null, 0), "storeIds missing");
        List<StoreId> tooMany = IntStream.range(0, 101).mapToObj(i -> StoreId.of(UUID.randomUUID())).toList();
        invalid(() -> cmd(MemberRole.STAFF, true, false, tooMany, 0), "more than 100");
        invalid(() -> cmd(MemberRole.STAFF, true, false, List.of(), -1), "version negative");
        invalid(() -> cmd(null, true, false, List.of(), 0), "role missing");
    }

    @Test
    @DisplayName("REMOVED: never refused for its shape; stored without stores (no access at all)")
    void removedLenient() {
        MemberSnapshotCmd oldOwner = cmd(MemberRole.OWNER, false, true, List.of(S1, S1), 7);
        assertThat(oldOwner.allStores()).isFalse();
        assertThat(oldOwner.storeIds()).isEmpty();
        MemberSnapshotCmd staff = cmd(MemberRole.STAFF, false, false, null, 2);
        assertThat(staff.storeIds()).isEmpty();
        invalid(() -> cmd(MemberRole.STAFF, false, false, List.of(), -1), "version negative");
    }

    @Test
    @DisplayName("the store list is copied: a later change of the caller's list does not change the command")
    void copied() {
        List<StoreId> stores = new ArrayList<>(List.of(S1));
        MemberSnapshotCmd c = cmd(MemberRole.STAFF, true, false, stores, 0);
        stores.add(S2);
        assertThat(c.storeIds()).containsExactly(S1);
    }
}
