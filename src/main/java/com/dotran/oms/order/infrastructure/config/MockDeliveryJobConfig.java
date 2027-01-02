package com.dotran.oms.order.infrastructure.config;

import com.dotran.oms.order.application.usecase.delivery.ApplyDeliveryReportUseCase;
import com.dotran.oms.order.infrastructure.client.MockDeliveryJob;
import com.dotran.oms.order.infrastructure.client.MockDeliveryProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

import java.time.Clock;

/** The mock partner's reports, next to {@link DeliveryPartnerConfig}: they need the database, its fees do not. */
@Configuration(proxyBeanMethods = false)
@Profile(DeliveryPartnerConfig.MOCK)
public class MockDeliveryJobConfig {

    @Bean
    MockDeliveryJob mockDeliveryJob(NamedParameterJdbcTemplate jdbc, ApplyDeliveryReportUseCase reports,
                                    MockDeliveryProperties properties, Clock clock) {
        return new MockDeliveryJob(jdbc, reports, properties, clock);
    }
}
