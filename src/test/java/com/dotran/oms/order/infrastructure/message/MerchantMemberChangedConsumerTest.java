package com.dotran.oms.order.infrastructure.message;

import com.dotran.oms.core.logging.MdcProperties;
import com.dotran.oms.core.logging.MdcPropagation;
import com.dotran.oms.core.message.OutboxPayloadDecoder;
import com.dotran.oms.order.application.command.access.MemberSnapshotCmd;
import com.dotran.oms.order.application.metrics.MemberProjectionMetrics;
import com.dotran.oms.order.application.service.access.InvalidMemberSnapshotException;
import com.dotran.oms.order.application.service.access.MemberSnapshotMismatchException;
import com.dotran.oms.order.application.usecase.access.ApplyMemberSnapshotUseCase;
import com.dotran.oms.order.application.usecase.access.ApplyMemberSnapshotUseCase.Outcome;
import com.dotran.oms.order.infrastructure.config.MessagingConfigTestAccess;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.MDC;
import org.springframework.kafka.annotation.KafkaListener;

import java.util.HashMap;
import java.util.Map;

import static com.dotran.oms.order.infrastructure.message.MerchantMemberChangedContractTest.MEMBER;
import static com.dotran.oms.order.infrastructure.message.MerchantMemberChangedContractTest.USER;
import static com.dotran.oms.order.infrastructure.message.MerchantMemberChangedContractTest.sample;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("MerchantMemberChangedConsumer")
class MerchantMemberChangedConsumerTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Mock private ApplyMemberSnapshotUseCase useCase;
    @Mock private MemberProjectionMetrics metrics;
    private MerchantMemberChangedConsumer consumer;

    @BeforeEach
    void setUp() {
        OutboxPayloadDecoder decoder = new OutboxPayloadDecoder(MessagingConfigTestAccess.decoderMapper(new ObjectMapper()));
        consumer = new MerchantMemberChangedConsumer(decoder, useCase, metrics, new MdcPropagation(new MdcProperties()));
    }

    private static ConsumerRecord<String, String> record(String key, String value) {
        return new ConsumerRecord<>("MerchantMemberChanged", 0, 11L, key, value);
    }

    private static String staff() {
        return sample("STAFF", "ACTIVE", false, "00000000-0000-0000-0000-00000000b001").toString();
    }

    @Test
    @DisplayName("maps (also the Debezium double-encoded form), applies, counts applied after the use case returned")
    void applies() throws Exception {
        when(useCase.apply(any())).thenReturn(Outcome.APPLIED, Outcome.SKIPPED);

        consumer.handle(record(MEMBER, staff()));
        consumer.handle(record(MEMBER, JSON.writeValueAsString(staff())));

        ArgumentCaptor<MemberSnapshotCmd> cmd = ArgumentCaptor.forClass(MemberSnapshotCmd.class);
        verify(useCase, org.mockito.Mockito.times(2)).apply(cmd.capture());
        assertThat(cmd.getValue().storeIds()).hasSize(1);
        verify(metrics).applied();
        verify(metrics).skipped();
    }

    @Test
    @DisplayName("MDC: eventId, merchantId and memberId while applying; never the member's user id")
    void mdc() throws Exception {
        Map<String, String> seen = new HashMap<>();
        when(useCase.apply(any())).thenAnswer(inv -> {
            seen.putAll(MDC.getCopyOfContextMap());
            return Outcome.APPLIED;
        });

        consumer.handle(record(MEMBER, staff()));

        assertThat(seen).containsKeys("eventId", "merchantId", "memberId").doesNotContainKey("userId");
        assertThat(seen.values()).doesNotContain(USER);
        assertThat(MDC.getCopyOfContextMap()).isNullOrEmpty();
    }

    @Test
    @DisplayName("a tombstone is ignored: the use case is never called, nothing counted")
    void tombstone() throws Exception {
        consumer.handle(record(MEMBER, null));
        verifyNoInteractions(useCase, metrics);
    }

    @Test
    @DisplayName("an invalid record never reaches the use case; a mismatch propagates unchanged; nothing counted")
    void failures() {
        assertThatThrownBy(() -> consumer.handle(record("bogus", staff())))
                .isInstanceOf(InvalidMemberSnapshotException.class);
        verify(useCase, never()).apply(any());

        MemberSnapshotMismatchException poison = new MemberSnapshotMismatchException();
        when(useCase.apply(any())).thenThrow(poison);
        assertThatThrownBy(() -> consumer.handle(record(MEMBER, staff()))).isSameAs(poison);
        verifyNoInteractions(metrics);
    }

    @Test
    @DisplayName("listener: literal topic, its own group, the switch, 5 records per poll")
    void listenerAttributes() throws Exception {
        KafkaListener listener = MerchantMemberChangedConsumer.class.getMethod("consume", ConsumerRecord.class)
                .getAnnotation(KafkaListener.class);
        assertThat(listener.topics()).containsExactly("MerchantMemberChanged");
        assertThat(listener.groupId()).isEqualTo("order-merchant-member-changed");
        assertThat(listener.autoStartup()).isEqualTo("${app.kafka.merchant-members.enabled:true}");
        assertThat(listener.properties()).containsExactly("max.poll.records=5");
    }
}
