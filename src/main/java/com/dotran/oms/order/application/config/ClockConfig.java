package com.dotran.oms.order.application.config;

import com.dotran.oms.order.application.support.Pause;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

/** The clock and the waiting of the use cases (tests pass their own). */
@Configuration(proxyBeanMethods = false)
public class ClockConfig {

    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    public Pause pause() {
        return duration -> Thread.sleep(duration.toMillis());
    }
}
