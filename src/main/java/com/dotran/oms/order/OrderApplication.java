package com.dotran.oms.order;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration;

/** Order bounded context (ADR 0007). Scans {@code com.dotran.oms} so the oms-core beans (request id, MDC, Swagger) load. */
// UserDetailsServiceAutoConfiguration excluded: the token chains (SecurityConfig) do not make it back off, and it would
// create a generated in-memory user and log its password.
@SpringBootApplication(scanBasePackages = "com.dotran.oms", exclude = UserDetailsServiceAutoConfiguration.class)
public class OrderApplication {

    public static void main(String[] args) {
        SpringApplication.run(OrderApplication.class, args);
    }
}
