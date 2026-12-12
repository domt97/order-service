package com.dotran.oms.order.infrastructure.config;

import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.kafka.config.TopicBuilder;

/**
 * The {@code MerchantMemberChanged} listener's dead-letter topic (1 partition, shared with inventory-service, which
 * declares it too), on unless {@code app.kafka.merchant-members.enabled=false}, the listener's switch. When the switch
 * is off, a WARN at startup: the access projection is frozen, so new members are refused and revocations never apply.
 */
@Configuration(proxyBeanMethods = false)
@Slf4j
public class MerchantMemberListenerConfig {

    static final String TOPIC = "MerchantMemberChanged";

    private final boolean enabled;

    public MerchantMemberListenerConfig(@Value("${app.kafka.merchant-members.enabled:true}") boolean enabled) {
        this.enabled = enabled;
    }

    @Bean
    @ConditionalOnProperty(name = "app.kafka.merchant-members.enabled", havingValue = "true", matchIfMissing = true)
    public NewTopic merchantMemberChangedDeadLetterTopic(@Value("${app.kafka.dlt-replicas:1}") int replicas) {
        return TopicBuilder.name(TOPIC + KafkaErrorHandlingConfig.DLT_SUFFIX).partitions(1).replicas(replicas).build();
    }

    @EventListener(ApplicationReadyEvent.class)
    public void warnWhenDisabled() {
        if (!enabled) {
            log.warn("MerchantMemberChanged listener is OFF: the store access projection is frozen, so new members "
                    + "are refused and removed members keep their access until it is turned on again.");
        }
    }
}
