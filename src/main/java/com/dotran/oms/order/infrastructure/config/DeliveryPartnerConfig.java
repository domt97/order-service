package com.dotran.oms.order.infrastructure.config;

import com.dotran.oms.order.application.client.DeliveryPartnerClient;
import com.dotran.oms.order.infrastructure.client.MockDeliveryPartnerClient;
import com.dotran.oms.order.infrastructure.client.MockDeliveryProperties;
import com.dotran.oms.order.infrastructure.client.NoDeliveryPartnerClient;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;

import java.util.List;

/**
 * Which delivery partner answers. Only the profile {@code mock-delivery} brings the mock with its fees and its reports
 * ({@link MockDeliveryJobConfig}), so the mock never touches real orders by accident. Without it there is no partner, and the service does not start with a setting on that
 * needs one.
 */
@Configuration(proxyBeanMethods = false)
public class DeliveryPartnerConfig {

    static final String MOCK = "mock-delivery";
    private static final List<String> NEED_A_PARTNER =
            List.of("app.delivery-quotes.enabled", "app.kafka.place-checkout.enabled");

    @Configuration(proxyBeanMethods = false)
    @Profile(MOCK)
    @EnableConfigurationProperties(MockDeliveryProperties.class)
    static class Mock {

        @Bean
        DeliveryPartnerClient mockDeliveryPartner(MockDeliveryProperties properties) {
            return new MockDeliveryPartnerClient(properties);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @Profile("!" + MOCK)
    static class None {

        @Bean
        DeliveryPartnerClient noDeliveryPartner(Environment environment) {
            for (String setting : NEED_A_PARTNER) {
                if (environment.getProperty(setting, Boolean.class, false)) {
                    throw new IllegalStateException(setting + " is on, but there is no delivery partner. Locally, add the "
                            + "profile " + MOCK + ".");
                }
            }
            return new NoDeliveryPartnerClient();
        }
    }
}
