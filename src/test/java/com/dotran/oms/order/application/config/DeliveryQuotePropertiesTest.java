package com.dotran.oms.order.application.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("app.delivery-quotes")
class DeliveryQuotePropertiesTest {

    @EnableConfigurationProperties(DeliveryQuoteProperties.class)
    static class Config {
    }

    private final ApplicationContextRunner empty = new ApplicationContextRunner().withUserConfiguration(Config.class);

    @Test
    @DisplayName("as committed: off, 5 s, 1 call and 10 requests at once, 24 h, purge every hour by 500; the same without any setting")
    void committed() {
        DeliveryQuoteProperties expected = new DeliveryQuoteProperties(false, Duration.ofSeconds(5), 1, 10,
                Duration.ofHours(24), new DeliveryQuoteProperties.Purge(Duration.ofHours(1), 500, Duration.ofSeconds(5)));
        assertThat(new DeliveryQuoteProperties(null, null, null, null, null, null)).isEqualTo(expected);
        empty.withInitializer(new ConfigDataApplicationContextInitializer()).run(context ->
                assertThat(context.getBean(DeliveryQuoteProperties.class)).isEqualTo(expected));
    }

    @Test
    @DisplayName("values that would stop every request or the purge: no start")
    void refused() {
        for (String setting : new String[]{"budget=0s", "permits=0", "max-in-progress=0", "valid-for=-1h",
                "purge.batch-size=0", "purge.batch-size=1001", "purge.run-budget=0s"}) {
            empty.withPropertyValues("app.delivery-quotes." + setting)
                    .run(context -> assertThat(context).as(setting).hasFailed());
        }
    }
}
