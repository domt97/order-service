package com.dotran.oms.order.infrastructure.config;

import com.dotran.oms.core.logging.LogSanitizer;
import com.dotran.oms.core.logging.MdcPropagation;
import com.dotran.oms.core.logging.MdcScope;
import com.dotran.oms.order.application.metrics.MemberProjectionMetrics;
import com.dotran.oms.order.application.metrics.SagaMetrics.FailureKind;
import com.dotran.oms.order.application.service.access.InvalidMemberSnapshotException;
import com.dotran.oms.order.application.service.access.MemberSnapshotMismatchException;
import com.dotran.oms.order.application.service.stock.InvalidStockReplyException;
import com.dotran.oms.order.application.support.DbFailures;
import com.dotran.oms.order.infrastructure.message.InvalidPlaceCheckoutMessageException;
import com.dotran.oms.order.infrastructure.message.KafkaMdc;
import com.fasterxml.jackson.core.JsonLocation;
import com.fasterxml.jackson.core.JsonProcessingException;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.kafka.listener.ConsumerRecordRecoverer;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.ExponentialBackOffWithMaxRetries;
import org.springframework.kafka.support.LoggingProducerListener;
import org.springframework.kafka.support.ProducerListener;
import org.springframework.util.backoff.BackOff;
import org.springframework.util.backoff.ExponentialBackOff;

import java.util.ArrayList;
import java.util.List;

/**
 * Error handling for every Kafka listener (as inventory-service). Contract errors go to {@code <topic>.DLT} at once;
 * database connection failures, a connection that broke during a transaction included, are retried without limit (backoff
 * up to 1 min); other failures 6 times, then the DLT.
 * <p>
 * Exception (departs from sa-messaging-events rule 5, topic {@code MerchantMemberChanged} only): a lock, statement or
 * transaction timeout ({@link DbFailures#kind} TRANSIENT) is also retried without limit, because a dead-lettered
 * membership snapshot can be a revocation that never applies. A one-row upsert has no input that times out every time.
 * The listener runs one thread, so while a record retries every member update of that instance waits: each failed
 * attempt on that topic logs a WARN and counts {@code order.access.projection.failed{kind}}.
 * <p>
 * The DLT log line never quotes the record: a parse error is logged as its exception classes and position only (no
 * message, no stack trace), because PlaceCheckout carries personal data (BR-ORD-15).
 */
@Configuration
@Slf4j
public class KafkaErrorHandlingConfig {

    static final String DLT_SUFFIX = ".DLT";
    static final int MAX_RETRIES = 6;
    static final long CONNECTION_FAILURE_MAX_INTERVAL_MS = 60_000L;
    static final String MERCHANT_MEMBER_CHANGED = "MerchantMemberChanged";

    @Bean
    public DefaultErrorHandler kafkaErrorHandler(KafkaOperations<?, ?> kafkaTemplate, MdcPropagation mdcPropagation,
                                                 MemberProjectionMetrics memberMetrics) {
        DeadLetterPublishingRecoverer deadLetter = new DeadLetterPublishingRecoverer(kafkaTemplate,
                // partition -1: let Kafka pick one, the DLT may have fewer partitions than the source topic
                (record, exception) -> new TopicPartition(record.topic() + DLT_SUFFIX, -1));
        return errorHandler(deadLetter, backOff(), mdcPropagation, memberMetrics);
    }

    /**
     * Replaces Boot's default, which logs the first 100 characters of a record whose send fails, at ERROR: the only
     * records sent here are dead letters, and a PlaceCheckout holds personal data (BR-ORD-15, BR-CRT-09).
     */
    @Bean
    public ProducerListener<Object, Object> kafkaProducerListener() {
        LoggingProducerListener<Object, Object> listener = new LoggingProducerListener<>();
        listener.setIncludeContents(false);
        return listener;
    }

    static DefaultErrorHandler errorHandler(ConsumerRecordRecoverer deadLetter, ExponentialBackOffWithMaxRetries backOff,
                                            MdcPropagation mdcPropagation, MemberProjectionMetrics memberMetrics) {
        ConsumerRecordRecoverer recoverer = (record, exception) -> {
            try (MdcScope mdc = KafkaMdc.open(record, mdcPropagation)) {
                String key = record.key() == null ? null : LogSanitizer.escape(String.valueOf(record.key()));
                if (hasParseError(exception)) {
                    log.error("Sending {} record key={} partition={} offset={} to {}{}: {}", record.topic(), key,
                            record.partition(), record.offset(), record.topic(), DLT_SUFFIX, describe(exception));
                } else {
                    log.error("Sending {} record key={} partition={} offset={} to {}{}: {}", record.topic(), key,
                            record.partition(), record.offset(), record.topic(), DLT_SUFFIX, describe(exception),
                            exception);
                }
                deadLetter.accept(record, exception);
            }
        };
        DefaultErrorHandler handler = new DefaultErrorHandler(recoverer, backOff);
        handler.setBackOffFunction(KafkaErrorHandlingConfig::backOffFor);
        handler.setRetryListeners((record, exception, attempt) ->
                memberFailure(record, exception, attempt, memberMetrics, mdcPropagation));
        handler.addNotRetryableExceptions(
                JsonProcessingException.class,
                InvalidPlaceCheckoutMessageException.class,
                InvalidStockReplyException.class,
                InvalidMemberSnapshotException.class,
                MemberSnapshotMismatchException.class,
                DataIntegrityViolationException.class);
        return handler;
    }

    /**
     * The back-off of one failure, or null for the default (6 retries, then the DLT): without limit for a connection
     * failure on every topic, and for a TRANSIENT failure on {@code MerchantMemberChanged} (see the class comment).
     */
    static BackOff backOffFor(ConsumerRecord<?, ?> record, Exception exception) {
        if (isConnectionFailure(exception)) {
            return connectionFailureBackOff();
        }
        if (MERCHANT_MEMBER_CHANGED.equals(record.topic()) && DbFailures.kind(exception) == FailureKind.TRANSIENT) {
            return connectionFailureBackOff();
        }
        return null;
    }

    /** The kind tag of a failed attempt: CONNECTION, TRANSIENT or OTHER. */
    static String failureKind(Throwable exception) {
        if (isConnectionFailure(exception)) {
            return "CONNECTION";
        }
        return DbFailures.kind(exception) == FailureKind.TRANSIENT ? "TRANSIENT" : "OTHER";
    }

    /** One WARN and one count per failed attempt of a membership snapshot; other topics are left to the recoverer. */
    static void memberFailure(ConsumerRecord<?, ?> record, Exception exception, int attempt,
                              MemberProjectionMetrics metrics, MdcPropagation mdcPropagation) {
        if (!MERCHANT_MEMBER_CHANGED.equals(record.topic())) {
            return;
        }
        String kind = failureKind(exception);
        metrics.failedAttempt(kind);
        try (MdcScope mdc = KafkaMdc.open(record, mdcPropagation)) {
            // The key is not validated yet: escaped. DbFailures.describe prints class names and SQL states only.
            log.warn("{} record key={} partition={} offset={} failed (attempt {}, {}): {}", record.topic(),
                    record.key() == null ? null : LogSanitizer.escape(String.valueOf(record.key())), record.partition(),
                    record.offset(), attempt, kind, DbFailures.describe(exception));
        }
    }

    static boolean hasParseError(Throwable exception) {
        for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
            if (cause instanceof JsonProcessingException) {
                return true;
            }
        }
        return false;
    }

    /** Exception classes of the chain; for a parse error its line and column; our own exceptions their message. */
    static String describe(Throwable exception) {
        List<String> parts = new ArrayList<>();
        for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
            String part = cause.getClass().getSimpleName();
            if (cause instanceof JsonProcessingException json) {
                JsonLocation at = json.getLocation();
                if (at != null) {
                    part += " at line " + at.getLineNr() + " column " + at.getColumnNr();
                }
            } else if (cause instanceof InvalidPlaceCheckoutMessageException
                    || cause instanceof InvalidStockReplyException
                    || cause instanceof InvalidMemberSnapshotException
                    || cause instanceof MemberSnapshotMismatchException) {
                // Names the field only, never its value.
                part += ": " + cause.getMessage();
            }
            parts.add(part);
        }
        return String.join(" <- ", parts);
    }

    /** Delegates to {@link DbFailures#isConnectionFailure} (shared with the saga jobs). */
    static boolean isConnectionFailure(Throwable exception) {
        return DbFailures.isConnectionFailure(exception);
    }

    static ExponentialBackOff connectionFailureBackOff() {
        ExponentialBackOff backOff = new ExponentialBackOff(1_000L, 2.0);
        backOff.setMaxInterval(CONNECTION_FAILURE_MAX_INTERVAL_MS);
        return backOff;
    }

    static ExponentialBackOffWithMaxRetries backOff() {
        // 1 + 2 + 4 + 8 + 10 + 10 s = 35 s between attempts (see the poll sizing in application.yaml)
        ExponentialBackOffWithMaxRetries backOff = new ExponentialBackOffWithMaxRetries(MAX_RETRIES);
        backOff.setInitialInterval(1_000L);
        backOff.setMultiplier(2.0);
        backOff.setMaxInterval(10_000L);
        return backOff;
    }
}
