package com.dotran.oms.order.infrastructure.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Turns on the jobs ({@code infrastructure/job}): reserve timeout, stock command re-send, accept deadline
 * and delivery quote purge. */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
public class SchedulingConfig {
}
