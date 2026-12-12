package com.dotran.oms.order.infrastructure.config;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.apache.kafka.clients.admin.NewTopic;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("MerchantMemberListenerConfig")
class MerchantMemberListenerConfigTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withUserConfiguration(MerchantMemberListenerConfig.class);

    @Test
    @DisplayName("application.yaml turns the listener on: exactly MerchantMemberChanged.DLT is declared, no WARN")
    void onByDefault() {
        runner.run(context -> {
            assertThat(context.getEnvironment().getProperty("app.kafka.merchant-members.enabled")).isEqualTo("true");
            assertThat(context.getBeansOfType(NewTopic.class).values()).singleElement()
                    .satisfies(t -> {
                        assertThat(t.name()).isEqualTo("MerchantMemberChanged.DLT");
                        assertThat(t.numPartitions()).isEqualTo(1);
                    });
            assertThat(warnings(context.getBean(MerchantMemberListenerConfig.class))).isEmpty();
        });
    }

    @Test
    @DisplayName("enabled=false: no DLT topic and a startup WARN that the projection is frozen")
    void offWarns() {
        runner.withPropertyValues("app.kafka.merchant-members.enabled=false").run(context -> {
            assertThat(context).doesNotHaveBean(NewTopic.class);
            assertThat(warnings(context.getBean(MerchantMemberListenerConfig.class)))
                    .singleElement().asString().contains("OFF").contains("frozen");
        });
    }

    private static java.util.List<String> warnings(MerchantMemberListenerConfig config) {
        Logger log = (Logger) LoggerFactory.getLogger(MerchantMemberListenerConfig.class);
        ListAppender<ILoggingEvent> logs = new ListAppender<>();
        logs.start();
        log.addAppender(logs);
        try {
            config.warnWhenDisabled();
        } finally {
            log.detachAppender(logs);
        }
        return logs.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
    }
}
