package com.dotran.oms.order.infrastructure.message;

import com.dotran.oms.core.logging.MdcKeys;
import com.dotran.oms.core.logging.MdcPropagation;
import com.dotran.oms.core.logging.MdcScope;
import com.dotran.oms.core.message.OutboxPayloadDecoder;
import com.dotran.oms.order.application.command.access.MemberSnapshotCmd;
import com.dotran.oms.order.application.metrics.MemberProjectionMetrics;
import com.dotran.oms.order.application.usecase.access.ApplyMemberSnapshotUseCase;
import com.dotran.oms.order.infrastructure.message.dto.MerchantMemberChangedMessage;
import com.fasterxml.jackson.core.JsonProcessingException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * stores-service's membership snapshots (ADR 0008), keyed by memberId, into the local access projection. Only maps and
 * calls the use case, which is idempotent by version. On by default; {@code app.kafka.merchant-members.enabled=false}
 * freezes the projection (a startup WARN says so). Poll sizing: see app.kafka.merchant-members in application.yaml.
 * The member's user id is never put in the MDC or a log line: oms-core's {@code userId} key means the signed-in actor,
 * and here the user is the subject of the event.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class MerchantMemberChangedConsumer {

    /** MDC key of the member (oms-core MdcKeys has none). */
    static final String MEMBER_ID = "memberId";

    private final OutboxPayloadDecoder payloadDecoder;
    private final ApplyMemberSnapshotUseCase useCase;
    private final MemberProjectionMetrics metrics;
    private final MdcPropagation mdcPropagation;

    // The topic is a literal: oms-workspace scripts/extract_facts.py reads it from the source.
    @KafkaListener(topics = "MerchantMemberChanged", groupId = "order-merchant-member-changed",
            autoStartup = "${app.kafka.merchant-members.enabled:true}", properties = "max.poll.records=5")
    public void consume(ConsumerRecord<String, String> record) throws JsonProcessingException {
        handle(record);
    }

    void handle(ConsumerRecord<String, String> record) throws JsonProcessingException {
        try (MdcScope mdc = KafkaMdc.open(record, mdcPropagation)) {
            if (record.value() == null) {
                log.warn("{} record without a value (tombstone); ignored", record.topic());
                return;
            }
            MerchantMemberChangedMessage message =
                    payloadDecoder.decode(record.value(), MerchantMemberChangedMessage.class);
            MemberSnapshotCmd cmd = MerchantMemberMapping.toCmd(record.key(), message);
            mdc.put(MdcKeys.EVENT_ID, cmd.eventId().getValue());
            mdc.put(MdcKeys.MERCHANT_ID, cmd.merchantId().getValue());
            mdc.put(MEMBER_ID, cmd.memberId());
            ApplyMemberSnapshotUseCase.Outcome outcome = useCase.apply(cmd);
            // Counted only here, after the use case's transaction committed.
            if (outcome == ApplyMemberSnapshotUseCase.Outcome.APPLIED) {
                metrics.applied();
            } else {
                metrics.skipped();
            }
            log.info("{} {}: memberId={} version={} active={}", record.topic(),
                    outcome == ApplyMemberSnapshotUseCase.Outcome.APPLIED ? "applied" : "skipped", cmd.memberId(),
                    cmd.version(), cmd.active());
        }
    }
}
