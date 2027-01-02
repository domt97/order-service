package com.dotran.oms.order.infrastructure.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Turns on the jobs ({@code infrastructure/job}): reserve timeout, stock command re-send, accept deadline,
 * delivery quote purge and delivery booking; with the profile mock-delivery also the mock partner's reports. */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
public class SchedulingConfig {
}
