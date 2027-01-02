package com.dotran.oms.order.infrastructure.config;

import com.dotran.oms.order.application.config.AcceptanceProperties;
import com.dotran.oms.order.application.config.CheckoutProperties;
import com.dotran.oms.order.application.config.DeliveryProperties;
import com.dotran.oms.order.application.config.DeliveryQuoteProperties;
import com.dotran.oms.order.application.config.StockSagaProperties;
import com.dotran.oms.order.infrastructure.client.ServiceTokenProperties;
import com.dotran.oms.order.infrastructure.client.StoresClientProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({CheckoutProperties.class, StockSagaProperties.class, StoresClientProperties.class,
        ServiceTokenProperties.class, AcceptanceProperties.class, DeliveryQuoteProperties.class, DeliveryProperties.class})
public class PropertiesConfig {
}
