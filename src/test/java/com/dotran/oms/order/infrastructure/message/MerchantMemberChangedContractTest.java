package com.dotran.oms.order.infrastructure.message;

import com.dotran.oms.order.application.command.access.MemberSnapshotCmd;
import com.dotran.oms.order.application.service.access.InvalidMemberSnapshotException;
import com.dotran.oms.order.domain.enums.MemberRole;
import com.dotran.oms.order.infrastructure.message.dto.MerchantMemberChangedMessage;
import com.dotran.oms.order.support.ContractSchemas;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Samples validate against the copied schema and map; every contract violation is refused by name, never by value. */
@DisplayName("MerchantMemberChanged contract and mapping")
class MerchantMemberChangedContractTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    static final String MEMBER = "00000000-0000-0000-0000-0000000aa001";
    static final String USER = "kc-7f3a1c2e";
    private static final String STORE_1 = "00000000-0000-0000-0000-00000000b001";
    private static final String STORE_2 = "00000000-0000-0000-0000-00000000b002";

    static ObjectNode sample(String role, String status, boolean allStores, String... stores) {
        ObjectNode n = JSON.createObjectNode()
                .put("eventId", UUID.randomUUID().toString())
                .put("eventType", "MerchantMemberChanged")
                .put("occurredAt", "2026-12-12T03:00:00Z")
                .put("merchantId", "00000000-0000-0000-0000-00000000a001")
                .put("memberId", MEMBER)
                .put("userId", USER)
                .put("role", role)
                .put("allStores", allStores)
                .put("status", status)
                .put("version", 3);
        ArrayNode ids = n.putArray("storeIds");
        for (String s : stores) {
            ids.add(s);
        }
        return n;
    }

    private static MemberSnapshotCmd map(String key, ObjectNode json) throws Exception {
        return MerchantMemberMapping.toCmd(key, JSON.treeToValue(json, MerchantMemberChangedMessage.class));
    }

    private static void refused(ObjectNode base, Consumer<ObjectNode> change, String rule) {
        ObjectNode json = base.deepCopy();
        change.accept(json);
        assertThatThrownBy(() -> map(MEMBER, json)).isInstanceOf(InvalidMemberSnapshotException.class)
                .hasMessageContaining(rule)
                .message().doesNotContain(USER).doesNotContain(MEMBER).doesNotContain("bogus");
    }

    @Test
    @DisplayName("an ACTIVE OWNER, an ACTIVE STAFF and a REMOVED old OWNER validate against the schema and map")
    void samples() throws Exception {
        ObjectNode owner = sample("OWNER", "ACTIVE", true);
        ObjectNode staff = sample("STAFF", "ACTIVE", false, STORE_1, STORE_2);
        ObjectNode removed = sample("OWNER", "REMOVED", false);
        for (ObjectNode n : new ObjectNode[]{owner, staff, removed}) {
            assertThat(ContractSchemas.validate("MerchantMemberChanged", n)).as(n.toString()).isEmpty();
        }
        MemberSnapshotCmd o = map(MEMBER, owner);
        assertThat(o.role()).isEqualTo(MemberRole.OWNER);
        assertThat(o.allStores()).isTrue();
        assertThat(o.active()).isTrue();
        assertThat(o.version()).isEqualTo(3);
        assertThat(o.userId().getValue()).isEqualTo(USER);
        MemberSnapshotCmd s = map(MEMBER, staff);
        assertThat(s.storeIds()).extracting(id -> id.getValue().toString()).containsExactly(STORE_1, STORE_2);
        MemberSnapshotCmd r = map(MEMBER, removed);
        assertThat(r.active()).isFalse();
        assertThat(r.storeIds()).isEmpty();
    }

    @Test
    @DisplayName("the schema itself refuses the shapes C1 rules out")
    void schemaShape() {
        assertThat(ContractSchemas.validate("MerchantMemberChanged", sample("MANAGER", "ACTIVE", true))).isNotEmpty();
        assertThat(ContractSchemas.validate("MerchantMemberChanged", sample("OWNER", "ACTIVE", true, STORE_1)))
                .isNotEmpty();
        assertThat(ContractSchemas.validate("MerchantMemberChanged", sample("OWNER", "ACTIVE", false))).isNotEmpty();
        assertThat(ContractSchemas.validate("MerchantMemberChanged", sample("STAFF", "REMOVED", false, STORE_1)))
                .isNotEmpty();
        assertThat(ContractSchemas.validate("MerchantMemberChanged", sample("OWNER", "REMOVED", true))).isNotEmpty();
    }

    @Test
    @DisplayName("ids, key and event type: refused by field name")
    void idsAndKey() throws Exception {
        ObjectNode ok = sample("STAFF", "ACTIVE", false, STORE_1);
        refused(ok, n -> n.put("eventType", "MerchantChanged"), "eventType");
        refused(ok, n -> n.remove("eventId"), "eventId missing");
        refused(ok, n -> n.put("merchantId", "1-2-3-4-5"), "merchantId not a uuid");
        refused(ok, n -> n.put("memberId", "bogus"), "memberId not a uuid");
        refused(ok, n -> n.putArray("storeIds").add("1-2-3-4-5"), "storeIds not a uuid");
        refused(ok, n -> n.putArray("storeIds").addNull(), "null entry");
        assertThatThrownBy(() -> map(null, ok)).hasMessageContaining("record key");
        assertThatThrownBy(() -> map(UUID.randomUUID().toString(), ok)).hasMessageContaining("record key");
        assertThatThrownBy(() -> map("bogus", ok)).hasMessageContaining("record key");
        assertThat(map(MEMBER.toUpperCase(), ok).memberId()).isEqualTo(UUID.fromString(MEMBER));
    }

    @Test
    @DisplayName("JSON types are checked, never coerced: \"true\", 1, \"3\" and a numeric userId are refused")
    void noCoercion() throws Exception {
        ObjectNode ok = sample("STAFF", "ACTIVE", false, STORE_1);
        refused(ok, n -> n.put("allStores", "false"), "allStores not a boolean");
        refused(ok, n -> n.put("allStores", 0), "allStores not a boolean");
        refused(ok, n -> n.remove("allStores"), "allStores missing");
        refused(ok, n -> n.put("version", "3"), "version not a number");
        refused(ok, n -> n.put("version", 1.5), "version not a whole number");
        refused(ok, n -> n.put("version", -1), "version negative");
        refused(ok, n -> n.put("version", new java.math.BigDecimal("1e30")), "version not a whole number");
        refused(ok, n -> n.putNull("version"), "version missing");
        refused(ok, n -> n.put("userId", 12345), "userId not a string");
        refused(ok, n -> n.put("storeIds", "bogus"), "storeIds not an array");
        ObjectNode whole = ok.deepCopy();
        whole.put("version", 3.0);
        assertThat(map(MEMBER, whole).version()).isEqualTo(3);
    }

    @Test
    @DisplayName("role, status, userId and the ACTIVE store rules")
    void values() {
        ObjectNode ok = sample("STAFF", "ACTIVE", false, STORE_1);
        refused(ok, n -> n.put("role", "bogus"), "role unknown");
        refused(ok, n -> n.put("status", "bogus"), "status unknown");
        refused(ok, n -> n.put("userId", ""), "userId not a valid user id");
        refused(ok, n -> n.put("userId", "a\u0001b"), "userId not a valid user id");
        refused(ok, n -> n.put("userId", "a\uD800b"), "userId not a valid user id");
        refused(ok, n -> n.put("userId", "x".repeat(256)), "userId not a valid user id");
        refused(ok, n -> n.putArray("storeIds").add(STORE_1).add(STORE_1), "duplicate");
        refused(ok, n -> {
            ArrayNode ids = n.putArray("storeIds");
            for (int i = 0; i < 101; i++) {
                ids.add(UUID.randomUUID().toString());
            }
        }, "more than 100");
        refused(ok, n -> n.put("allStores", true), "allStores");
        refused(sample("OWNER", "ACTIVE", true), n -> n.putArray("storeIds").add(STORE_1), "storeIds must be empty");
    }

    @Test
    @DisplayName("REMOVED: allStores and storeIds are not read at all, so a revocation is never refused for its shape")
    void removedNotRead() throws Exception {
        ObjectNode removed = sample("OWNER", "REMOVED", false);
        removed.put("allStores", "bogus");
        removed.put("storeIds", 42);
        MemberSnapshotCmd cmd = map(MEMBER, removed);
        assertThat(cmd.active()).isFalse();
        assertThat(cmd.allStores()).isFalse();
        assertThat(cmd.storeIds()).isEmpty();
        refused(sample("STAFF", "REMOVED", false), n -> n.put("userId", 1), "userId not a string");
    }
}
