package com.dotran.oms.order.infrastructure.message;

import com.dotran.oms.core.logging.MdcProperties;
import com.dotran.oms.core.logging.MdcPropagation;
import com.dotran.oms.core.message.OutboxPayloadDecoder;
import com.dotran.oms.order.application.usecase.checkout.PlaceCheckoutUseCase;
import com.dotran.oms.order.infrastructure.config.MessagingConfigTestAccess;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.MockProducer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.logging.LogLevel;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.listener.adapter.HandlerAdapter;
import org.springframework.kafka.listener.adapter.RecordMessagingMessageListenerAdapter;
import org.springframework.messaging.handler.annotation.support.DefaultMessageHandlerMethodFactory;

import java.lang.reflect.Method;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The shipped logging settings (application.yaml) with the root logger at TRACE: a PlaceCheckout goes to the consumer
 * through the classes a listener container uses and is sent to its DLT with a KafkaTemplate, and no log line holds its
 * delivery data or note (BR-ORD-15, BR-CRT-09). An empty context and a mock producer: no broker, no database. The Kafka
 * client's own loggers are covered by the pins in CoreProfileConfigTest only.
 */
@SpringBootTest(classes = PlaceCheckoutLoggingTest.Empty.class, webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = "logging.level.root=TRACE")
@ExtendWith(OutputCaptureExtension.class)
@DisplayName("No personal data of a PlaceCheckout in the logs, root at TRACE")
class PlaceCheckoutLoggingTest {

    private static final String[] PINNED = {"org.springframework.messaging", "org.springframework.kafka"};
    private static final String NOTE = "call my sister";
    private static final String VALUE = PlaceCheckoutConsumerTest.MESSAGE.replace("\"quantity\":2",
            "\"quantity\":2,\"note\":\"" + NOTE + "\"");

    @Configuration
    static class Empty {
    }

    private final LoggingSystem logging = LoggingSystem.get(getClass().getClassLoader());

    @AfterEach
    void putTheLevelsBack() {
        // Logging is per JVM: at TRACE, the next test class would print its whole configuration while it starts.
        logging.setLogLevel(LoggingSystem.ROOT_LOGGER_NAME, LogLevel.INFO);
        for (String logger : PINNED) {
            logging.setLogLevel(logger, LogLevel.INFO);
        }
    }

    @Test
    @DisplayName("with the pins: nothing; with either pin lifted the record is there")
    void nothingLeaks(CapturedOutput output) throws Exception {
        deliver();
        assertThat(output.getAll()).as("the call did happen, and TRACE is on")
                .contains("PlaceCheckout handled").contains("TRACE")
                .doesNotContain(NOTE, "Le Loi", "Nguyen", "0901234567");

        // The control, one logger at a time: the same call does print the record.
        for (String logger : PINNED) {
            int before = output.getAll().length();
            logging.setLogLevel(logger, LogLevel.TRACE);
            deliver();
            logging.setLogLevel(logger, LogLevel.INFO);
            assertThat(output.getAll().substring(before)).as(logger).contains(NOTE, "Le Loi", "0901234567");
        }
    }

    private static void deliver() throws Exception {
        PlaceCheckoutUseCase useCase = mock(PlaceCheckoutUseCase.class);
        when(useCase.place(any())).thenReturn(PlaceCheckoutUseCase.PlaceCheckoutOutcome.PLACEMENT_STARTED);
        PlaceCheckoutConsumer consumer = new PlaceCheckoutConsumer(
                new OutboxPayloadDecoder(MessagingConfigTestAccess.decoderMapper(new ObjectMapper())), useCase,
                new MdcPropagation(new MdcProperties()));
        Method method = PlaceCheckoutConsumer.class.getMethod("consume", ConsumerRecord.class);
        DefaultMessageHandlerMethodFactory factory = new DefaultMessageHandlerMethodFactory();
        factory.afterPropertiesSet();
        RecordMessagingMessageListenerAdapter<String, String> adapter =
                new RecordMessagingMessageListenerAdapter<>(consumer, method);
        adapter.setHandlerMethod(new HandlerAdapter(factory.createInvocableHandlerMethod(consumer, method)));
        adapter.onMessage(new ConsumerRecord<>("PlaceCheckout", 0, 7L, PlaceCheckoutConsumerTest.CART, VALUE), null, null);

        ProducerFactory<String, String> producers = mock();
        when(producers.createProducer()).thenReturn(
                new MockProducer<>(true, new StringSerializer(), new StringSerializer()));
        new KafkaTemplate<>(producers).send("PlaceCheckout.DLT", PlaceCheckoutConsumerTest.CART, VALUE).get();
    }
}
