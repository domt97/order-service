package com.dotran.oms.order.infrastructure.message;

import com.dotran.oms.order.application.service.access.InvalidMemberSnapshotException;
import com.dotran.oms.order.application.service.access.MemberSnapshotMismatchException;
import com.dotran.oms.order.support.PostgresIT;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** A record as Debezium delivers it, through the consumer and the service into store_access; never an outbox row. */
@DisplayName("MerchantMemberChanged consumer")
class MerchantMemberChangedConsumerIT extends PostgresIT {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String MEMBER = "00000000-0000-0000-0000-0000000aa001";
    private static final String MERCHANT = "00000000-0000-0000-0000-00000000a001";
    private static final String STORE = "00000000-0000-0000-0000-00000000b001";

    @Autowired
    private MerchantMemberChangedConsumer consumer;

    private static ObjectNode snapshot(String status, String merchant, int version) {
        ObjectNode n = JSON.createObjectNode()
                .put("eventId", UUID.randomUUID().toString())
                .put("eventType", "MerchantMemberChanged")
                .put("occurredAt", "2026-12-12T03:00:00Z")
                .put("merchantId", merchant)
                .put("memberId", MEMBER)
                .put("userId", "kc-user-1")
                .put("role", "STAFF")
                .put("allStores", false)
                .put("status", status)
                .put("version", version);
        n.putArray("storeIds").add(STORE);
        return n;
    }

    /** Debezium's outbox route delivers the payload as a JSON string inside JSON. */
    private void deliver(ObjectNode payload) throws Exception {
        consumer.consume(new ConsumerRecord<>("MerchantMemberChanged", 0, 1L, MEMBER,
                JSON.writeValueAsString(payload.toString())));
    }

    private int rows(String where) {
        return count("SELECT count(*) FROM store_access WHERE member_id = CAST(? AS uuid) AND " + where, MEMBER);
    }

    @Test
    @DisplayName("a snapshot lands as a row; its redelivery changes nothing; REMOVED clears the stores")
    void flow() throws Exception {
        ObjectNode v1 = snapshot("ACTIVE", MERCHANT, 1);
        deliver(v1);
        assertThat(rows("active AND version = 1 AND store_ids = ARRAY[CAST('" + STORE + "' AS uuid)]")).isEqualTo(1);
        deliver(v1);
        assertThat(rows("version = 1")).isEqualTo(1);

        deliver(snapshot("REMOVED", MERCHANT, 2));
        assertThat(rows("NOT active AND version = 2 AND cardinality(store_ids) = 0")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM outbox_events")).isZero();
    }

    @Test
    @DisplayName("every poison path writes nothing and no outbox row: bad JSON, bad shape, wrong key, mismatch")
    void poisonWritesNothing() throws Exception {
        deliver(snapshot("ACTIVE", MERCHANT, 1));

        assertThatThrownBy(() -> consumer.consume(new ConsumerRecord<>("MerchantMemberChanged", 0, 2L, MEMBER, "{")))
                .isInstanceOf(com.fasterxml.jackson.core.JsonProcessingException.class);
        ObjectNode badShape = snapshot("ACTIVE", MERCHANT, 5);
        badShape.put("allStores", true);
        assertThatThrownBy(() -> deliver(badShape)).isInstanceOf(InvalidMemberSnapshotException.class);
        assertThatThrownBy(() -> consumer.consume(new ConsumerRecord<>("MerchantMemberChanged", 0, 3L,
                UUID.randomUUID().toString(), snapshot("ACTIVE", MERCHANT, 5).toString())))
                .isInstanceOf(InvalidMemberSnapshotException.class);
        assertThatThrownBy(() -> deliver(snapshot("ACTIVE", UUID.randomUUID().toString(), 5)))
                .isInstanceOf(MemberSnapshotMismatchException.class);

        assertThat(rows("version = 1")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM store_access")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM outbox_events")).isZero();
    }
}
