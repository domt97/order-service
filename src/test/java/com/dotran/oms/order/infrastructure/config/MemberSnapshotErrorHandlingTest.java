package com.dotran.oms.order.infrastructure.config;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.dotran.oms.core.logging.MdcProperties;
import com.dotran.oms.core.logging.MdcPropagation;
import com.dotran.oms.order.application.metrics.MemberProjectionMetrics;
import com.dotran.oms.order.application.service.access.InvalidMemberSnapshotException;
import com.dotran.oms.order.application.service.access.MemberSnapshotMismatchException;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.kafka.listener.ConsumerRecordRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.kafka.listener.ListenerExecutionFailedException;
import org.springframework.transaction.TransactionTimedOutException;

import java.sql.SQLException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/** P2: transient database failures of MerchantMemberChanged are retried without limit, and each attempt is visible. */
@DisplayName("KafkaErrorHandlingConfig: MerchantMemberChanged")
class MemberSnapshotErrorHandlingTest {

    private static final String MEMBERS = "MerchantMemberChanged";
    private static final MdcPropagation MDC = new MdcPropagation(new MdcProperties());

    private final Logger log = (Logger) LoggerFactory.getLogger(KafkaErrorHandlingConfig.class);
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();

    @BeforeEach
    void attach() {
        logs.start();
        log.addAppender(logs);
    }

    @AfterEach
    void detach() {
        log.detachAppender(logs);
    }

    private static ConsumerRecord<String, String> record(String topic, String key) {
        return new ConsumerRecord<>(topic, 0, 9L, key, "{}");
    }

    private static Exception wrapped(Exception cause) {
        return new ListenerExecutionFailedException("listener failed", cause);
    }

    /** What Spring 6.1 actually throws for a Postgres lock timeout (StoreAccessSqlIT): not CannotAcquireLockException. */
    private static Exception lockTimeout() {
        return wrapped(new UncategorizedSQLException("upsert", "INSERT ...", new SQLException("lock timeout", "55P03")));
    }

    @Test
    @DisplayName("an invalid or mismatched snapshot goes to the DLT at once; describe names the rule, not a value")
    void poisonNotRetried() {
        var handler = KafkaErrorHandlingConfig.errorHandler(mock(ConsumerRecordRecoverer.class),
                KafkaErrorHandlingConfig.backOff(), new MdcPropagation(new MdcProperties()),
                mock(MemberProjectionMetrics.class));
        assertThat(handler.removeClassification(InvalidMemberSnapshotException.class)).isFalse();
        assertThat(handler.removeClassification(MemberSnapshotMismatchException.class)).isFalse();
        assertThat(KafkaErrorHandlingConfig.describe(new InvalidMemberSnapshotException("userId not a valid user id")))
                .isEqualTo("InvalidMemberSnapshotException: userId not a valid user id");
        assertThat(KafkaErrorHandlingConfig.describe(new MemberSnapshotMismatchException()))
                .isEqualTo("MemberSnapshotMismatchException: member already stored for another merchant or user");
    }

    @Test
    @DisplayName("lock, statement and transaction timeouts on MerchantMemberChanged: capped back-off without limit")
    void transientRetriedWithoutLimit() {
        var members = record(MEMBERS, "k");
        assertThat(KafkaErrorHandlingConfig.backOffFor(members, lockTimeout())).isNotNull();
        assertThat(KafkaErrorHandlingConfig.backOffFor(members,
                wrapped(new QueryTimeoutException("x", new SQLException("cancel", "57014"))))).isNotNull();
        assertThat(KafkaErrorHandlingConfig.backOffFor(members, wrapped(new TransactionTimedOutException("x"))))
                .isNotNull();
    }

    @Test
    @DisplayName("P2 is this topic only and transient only: stock replies keep 6 retries; other failures too")
    void scope() {
        assertThat(KafkaErrorHandlingConfig.backOffFor(record("StockReserved", "k"), lockTimeout())).isNull();
        assertThat(KafkaErrorHandlingConfig.backOffFor(record(MEMBERS, "k"),
                wrapped(new IllegalStateException("store_access row vanished after a conflict")))).isNull();
        assertThat(KafkaErrorHandlingConfig.backOffFor(record("StockReserved", "k"),
                wrapped(new DataAccessResourceFailureException("down")))).isNotNull();
        assertThat(KafkaErrorHandlingConfig.backOffFor(record(MEMBERS, "k"),
                wrapped(new DataAccessResourceFailureException("down")))).isNotNull();
    }

    @Test
    @DisplayName("the real handler: a lock timeout on MerchantMemberChanged is never dead-lettered, each attempt counted; "
            + "on StockReserved it is dead-lettered after 6 retries")
    void wiring() {
        MemberProjectionMetrics metrics = mock(MemberProjectionMetrics.class);
        ConsumerRecordRecoverer deadLetter = mock(ConsumerRecordRecoverer.class);
        DefaultErrorHandler handler = KafkaErrorHandlingConfig.errorHandler(deadLetter,
                KafkaErrorHandlingConfig.backOff(), MDC, metrics);
        @SuppressWarnings("unchecked")
        Consumer<String, String> consumer = mock(Consumer.class);
        MessageListenerContainer container = mock(MessageListenerContainer.class); // not running: no back-off sleep

        // Not recovered → the handler seeks back and throws, so the container polls the record again.
        ConsumerRecord<String, String> member = record(MEMBERS, "k");
        for (int attempt = 1; attempt <= 10; attempt++) {
            assertThatThrownBy(() -> handler.handleRemaining(lockTimeout(), List.of(member), consumer, container))
                    .as("attempt %d is retried", attempt).hasMessageContaining("Seek to current");
        }
        verify(deadLetter, never()).accept(any(), any());
        verify(metrics, times(10)).failedAttempt("TRANSIENT");

        ConsumerRecord<String, String> reply = record("StockReserved", "k");
        for (int attempt = 1; attempt <= 6; attempt++) {
            assertThatThrownBy(() -> handler.handleRemaining(lockTimeout(), List.of(reply), consumer, container))
                    .hasMessageContaining("Seek to current");
        }
        handler.handleRemaining(lockTimeout(), List.of(reply), consumer, container); // 7th delivery: recovered
        verify(deadLetter).accept(any(), any());
        verify(metrics, times(10)).failedAttempt(any());
    }

    @Test
    @DisplayName("each failed attempt on MerchantMemberChanged: one WARN (key escaped) and failed{kind}; other topics: nothing")
    void failedAttemptSignal() {
        MemberProjectionMetrics metrics = mock(MemberProjectionMetrics.class);
        KafkaErrorHandlingConfig.memberFailure(record(MEMBERS, "a\nforged line"), lockTimeout(), 2, metrics, MDC);
        KafkaErrorHandlingConfig.memberFailure(record(MEMBERS, "k"),
                wrapped(new DataAccessResourceFailureException("down")), 1, metrics, MDC);
        KafkaErrorHandlingConfig.memberFailure(record(MEMBERS, "k"), wrapped(new IllegalStateException("x")), 1, metrics, MDC);
        verify(metrics).failedAttempt("TRANSIENT");
        verify(metrics).failedAttempt("CONNECTION");
        verify(metrics).failedAttempt("OTHER");

        assertThat(logs.list).hasSize(3);
        String first = logs.list.get(0).getFormattedMessage();
        assertThat(first).contains("attempt 2").contains("TRANSIENT").contains("55P03").doesNotContain("\n");
        assertThat(logs.list.get(0).getMDCPropertyMap()).containsEntry("kafkaTopic", MEMBERS)
                .containsKey("requestId");

        MemberProjectionMetrics other = mock(MemberProjectionMetrics.class);
        KafkaErrorHandlingConfig.memberFailure(record("StockReserved", "k"), lockTimeout(), 1, other, MDC);
        verifyNoInteractions(other);
        assertThat(logs.list).hasSize(3);
    }
}
