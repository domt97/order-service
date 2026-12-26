package com.dotran.oms.order.infrastructure.config;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.dotran.oms.core.logging.MdcProperties;
import com.dotran.oms.core.logging.MdcPropagation;
import com.dotran.oms.core.message.OutboxPayloadDecoder;
import com.dotran.oms.order.infrastructure.message.InvalidPlaceCheckoutMessageException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.kafka.KafkaAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.kafka.listener.ConsumerRecordRecoverer;
import org.springframework.kafka.listener.ListenerExecutionFailedException;
import org.springframework.kafka.support.LoggingProducerListener;
import org.springframework.test.util.ReflectionTestUtils;

import java.sql.SQLException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.mock;

@DisplayName("KafkaErrorHandlingConfig")
class KafkaErrorHandlingConfigTest {

    private static final String PHONE = "0901234567";

    @Test
    @DisplayName("a parse error never quotes the record: not in the exception message, not in the DLT log text")
    void noPersonalDataInParseErrors() {
        OutboxPayloadDecoder decoder = new OutboxPayloadDecoder(MessagingConfig.withoutSourceInErrors(new ObjectMapper()));
        String broken = "{\"delivery\":{\"recipientName\":\"Nguyen Van A\",\"phone\":\"" + PHONE + "\"},\"stores\":[";
        Throwable error = catchThrowable(() -> decoder.decode(broken, Object.class));
        assertThat(error).isInstanceOf(JsonProcessingException.class);
        assertThat(error.getMessage()).doesNotContain(PHONE).doesNotContain("Nguyen");

        Throwable wrapped = new ListenerExecutionFailedException("listener failed", error);
        assertThat(KafkaErrorHandlingConfig.hasParseError(wrapped)).isTrue();
        assertThat(KafkaErrorHandlingConfig.describe(wrapped))
                .contains("JsonEOFException").contains("line").doesNotContain(PHONE).doesNotContain("Nguyen");
    }

    @Test
    @DisplayName("our own invalid-message exception names the field; other errors are not parse errors")
    void describeOwn() {
        assertThat(KafkaErrorHandlingConfig.describe(new InvalidPlaceCheckoutMessageException("cartId missing or not a UUID")))
                .isEqualTo("InvalidPlaceCheckoutMessageException: cartId missing or not a UUID");
        assertThat(KafkaErrorHandlingConfig.hasParseError(new IllegalStateException("x"))).isFalse();
        assertThat(KafkaErrorHandlingConfig.describe(
                new com.dotran.oms.order.application.service.stock.InvalidStockReplyException("orderId missing")))
                .isEqualTo("InvalidStockReplyException: orderId missing");
    }

    @Test
    @DisplayName("contract errors are not retried; a connection failure is, without limit; a cancelled statement is not one")
    void classification() {
        var handler = KafkaErrorHandlingConfig.errorHandler(mock(ConsumerRecordRecoverer.class),
                KafkaErrorHandlingConfig.backOff(), new MdcPropagation(new MdcProperties()),
                mock(com.dotran.oms.order.application.metrics.MemberProjectionMetrics.class));
        assertThat(handler.removeClassification(JsonProcessingException.class)).isFalse();
        assertThat(handler.removeClassification(InvalidPlaceCheckoutMessageException.class)).isFalse();
        assertThat(handler.removeClassification(DataIntegrityViolationException.class)).isFalse();
        assertThat(handler.removeClassification(
                com.dotran.oms.order.application.service.stock.InvalidStockReplyException.class)).isFalse();
        assertThat(KafkaErrorHandlingConfig.isConnectionFailure(new DataAccessResourceFailureException("down"))).isTrue();
        assertThat(KafkaErrorHandlingConfig.isConnectionFailure(new DataAccessResourceFailureException("cancelled",
                new SQLException("canceling statement", "57014")))).isFalse();
    }

    @Test
    @DisplayName("a failed send to the DLT: the log line names the topic, never the record's contents")
    void producerListenerWithoutContents() {
        Logger logger = (Logger) LoggerFactory.getLogger(LoggingProducerListener.class);
        ListAppender<ILoggingEvent> logs = new ListAppender<>();
        logs.start();
        logger.addAppender(logs);
        try {
            ProducerRecord<Object, Object> out = new ProducerRecord<>("PlaceCheckout.DLT", "cart",
                    "{\"phone\":\"" + PHONE + "\"}");
            new KafkaErrorHandlingConfig().kafkaProducerListener().onError(out, null, new RuntimeException("down"));
            assertThat(logs.list).singleElement().satisfies(line -> assertThat(line.getFormattedMessage())
                    .contains("PlaceCheckout.DLT").doesNotContain(PHONE));

            // The control: Boot's default listener does print it.
            new LoggingProducerListener<>().onError(out, null, new RuntimeException("down"));
            assertThat(logs.list.get(1).getFormattedMessage()).contains(PHONE);
        } finally {
            logger.detachAppender(logs);
        }
    }

    @Test
    @DisplayName("the application's KafkaTemplate uses that listener, not Boot's default")
    void producerListenerIsWired() {
        new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(KafkaAutoConfiguration.class))
                .withUserConfiguration(KafkaErrorHandlingConfig.class)
                .withBean(MdcPropagation.class, () -> new MdcPropagation(new MdcProperties()))
                .withBean(com.dotran.oms.order.application.metrics.MemberProjectionMetrics.class,
                        () -> mock(com.dotran.oms.order.application.metrics.MemberProjectionMetrics.class))
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    // By its setting: Boot's default listener has the same bean name.
                    Object listener = ReflectionTestUtils.getField(context.getBean(KafkaTemplate.class),
                            "producerListener");
                    assertThat(listener).isInstanceOf(LoggingProducerListener.class);
                    assertThat(ReflectionTestUtils.getField(listener, "includeContents")).isEqualTo(false);
                });
    }
}
