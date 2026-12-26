package com.dotran.oms.order;

import com.dotran.oms.core.logging.MdcProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.Environment;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * application.yaml includes the profile {@code core}, so oms-core's {@code application-core.yaml} supplies the settings
 * every OMS service shares. This test loads the configuration files the way Spring Boot does (no beans, no database) and
 * fails if the profile is no longer included or oms-core stops shipping the file: the AWS client settings below are
 * defined only there.
 */
class CoreProfileConfigTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer());

    @Test
    @DisplayName("the core profile is included and supplies the shared settings")
    void coreProfileSuppliesSharedSettings() {
        runner.run(context -> {
            Environment env = context.getEnvironment();
            assertThat(env.getActiveProfiles()).contains("core");
            // only in oms-core's application-core.yaml
            assertThat(env.getProperty("springdoc.api-docs.path")).isEqualTo("/api-docs");
            assertThat(env.getProperty("aws.region")).isNotBlank();
            assertThat(env.getProperty("aws.endpoint")).isNotBlank();
            assertThat(env.getProperty("aws.access-key")).isNotBlank();
            assertThat(env.getProperty("aws.secret-key")).isNotBlank();
        });
    }

    @Test
    @DisplayName("the service's own settings are still read from application.yaml: name, port, schema")
    void serviceSettingsAreKept() {
        runner.run(context -> {
            Environment env = context.getEnvironment();
            assertThat(env.getProperty("spring.application.name")).isEqualTo("order-service");
            assertThat(env.getProperty("server.port")).isEqualTo("8068");
            assertThat(env.getProperty("spring.flyway.schemas")).isEqualTo("orders");
            assertThat(env.getProperty("spring.flyway.baseline-on-migrate")).isNull();
        });
    }

    @Test
    @DisplayName("BR-ORD-15: server error detail off; Flyway has no connection of its own (it uses the DataSource)")
    void noServerErrorDetail() {
        runner.run(context -> {
            Environment env = context.getEnvironment();
            assertThat(env.getProperty("spring.datasource.hikari.data-source-properties.logServerErrorDetail"))
                    .isEqualTo("false");
            assertThat(env.getProperty("spring.flyway.url")).isNull();
            assertThat(env.getProperty("spring.flyway.user")).isNull();
            assertThat(env.getProperty("spring.flyway.password")).isNull();
        });
    }

    @Test
    @DisplayName("socketTimeout 15 s: ends a transaction whose network is gone; above every transaction timeout (10 s)")
    void socketTimeout() {
        runner.run(context -> assertThat(context.getEnvironment()
                .getProperty("spring.datasource.hikari.data-source-properties.socketTimeout")).isEqualTo("15"));
    }

    @Test
    @DisplayName("pool 20, scheduler pool 4 (one per job), actuator exposes health and metrics only, on port 9068")
    void poolsAndActuator() {
        runner.run(context -> {
            Environment env = context.getEnvironment();
            assertThat(env.getProperty("spring.datasource.hikari.maximum-pool-size")).isEqualTo("20");
            assertThat(env.getProperty("spring.task.scheduling.pool.size")).isEqualTo("4");
            assertThat(env.getProperty("management.endpoints.web.exposure.include")).isEqualTo("health,metrics");
            assertThat(env.getProperty("management.server.port")).isEqualTo("9068");
            assertThat(env.getProperty("app.logging.http.enabled")).as("it prints every parameter").isEqualTo("false");
        });
    }

    @Test
    @DisplayName("MDC: orderId from the path, as a UUID, next to oms-core's defaults; the configuration passes oms-core's startup check")
    void mdcOrderId() {
        runner.withConfiguration(org.springframework.boot.autoconfigure.AutoConfigurations.of(
                        org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration.class))
                .withUserConfiguration(MdcProperties.class).run(context -> {
            assertThat(context).hasNotFailed();
            MdcProperties mdc = context.getBean(MdcProperties.class);
            MdcProperties.Field orderId = mdc.getFields().get("orderId");
            assertThat(orderId.getFormat()).isEqualTo(MdcProperties.Format.UUID);
            assertThat(orderId.getSources()).containsExactly(MdcProperties.Source.PATH);
            assertThat(mdc.getFields()).containsKeys("merchantId", "storeId");
        });
    }

    @Test
    @DisplayName("acceptance: window 5 min; deadline job on, every 10 s, 50 orders, 5 s budget")
    void acceptance() {
        runner.run(context -> {
            Environment env = context.getEnvironment();
            assertThat(env.getProperty("app.acceptance.window")).isEqualTo("PT5M");
            assertThat(env.getProperty("app.acceptance.job.enabled")).isEqualTo("true");
            assertThat(env.getProperty("app.acceptance.job.delay")).isEqualTo("PT10S");
            assertThat(env.getProperty("app.acceptance.job.batch-size")).isEqualTo("50");
            assertThat(env.getProperty("app.acceptance.job.run-budget")).isEqualTo("PT5S");
        });
    }

    @Test
    @DisplayName("a request body stays out of messages and parameters: no JSON source in a parse error, no form content filter")
    void requestBodies() {
        runner.run(context -> {
            Environment env = context.getEnvironment();
            assertThat(env.getProperty("spring.jackson.parser.include-source-in-location")).isEqualTo("false");
            assertThat(env.getProperty("spring.mvc.formcontent.filter.enabled")).isEqualTo("false");
        });
    }

    @Test
    @DisplayName("the loggers that would print the service token, a delivery address or a note stay at INFO, whatever the root level")
    void secretLoggersPinned() {
        runner.withPropertyValues("logging.level.root=DEBUG").run(context -> {
            Environment env = context.getEnvironment();
            for (String logger : new String[]{"sun.net.www.protocol.http.HttpURLConnection",
                    "org.springframework.web.client", "org.springframework.kafka", "org.apache.kafka",
                    "org.springframework.messaging", "org.springframework.jdbc.core", "org.postgresql",
                    "org.springframework.web.servlet.mvc.method.annotation",
                    "org.springframework.web.servlet.mvc.method.annotation.ExceptionHandlerExceptionResolver",
                    "org.springframework.http", "org.springframework.web.HttpLogging",
                    "org.springframework.web.method.HandlerMethod", "org.springframework.web.servlet.DispatcherServlet",
                    "org.springframework.security.web", "org.apache.tomcat", "org.apache.catalina",
                    "org.apache.coyote"}) {
                assertThat(env.getProperty("logging.level[" + logger + "]")).as(logger).isEqualTo("INFO");
            }
        });
    }
}
