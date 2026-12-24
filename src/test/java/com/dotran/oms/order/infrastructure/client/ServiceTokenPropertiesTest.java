package com.dotran.oms.order.infrastructure.client;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

/** {@code app.clients.service-token} as committed, and what stops the startup. */
@DisplayName("app.clients.service-token")
class ServiceTokenPropertiesTest {

    private static final String URI = "http://idp/realms/oms/protocol/openid-connect/token";

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer());

    private ServiceTokenProperties bind(String... extra) {
        ServiceTokenProperties[] props = new ServiceTokenProperties[1];
        runner.withPropertyValues(extra).run(context -> props[0] = Binder.get(context.getEnvironment())
                .bind("app.clients.service-token", ServiceTokenProperties.class).get());
        return props[0];
    }

    @Test
    @DisplayName("application.yaml: client order-service, 1 s to connect, 2 s for a fetch; valid once both variables are set")
    void committed() {
        ServiceTokenProperties p = bind("OMS_SERVICE_TOKEN_URI=" + URI, "ORDER_SERVICE_CLIENT_SECRET=s3cret");

        assertThat(p.clientId()).isEqualTo("order-service");
        assertThat(p.uri()).isEqualTo(URI);
        assertThat(p.connectTimeout()).isEqualTo(Duration.ofSeconds(1));
        assertThat(p.callTimeout()).isEqualTo(Duration.ofSeconds(2));
        p.validate();
    }

    @Test
    @DisplayName("localdev: the local Keycloak and its example secret")
    void localdev() {
        ServiceTokenProperties p = bind("spring.profiles.active=localdev");

        assertThat(p.uri()).isEqualTo("http://localhost:8180/realms/oms/protocol/openid-connect/token");
        p.validate();
    }

    @Test
    @DisplayName("a variable that is not set: the startup error names it")
    void missingVariables() {
        // Binder without Spring's placeholder check leaves the text ${NAME}, which must not pass as a value.
        assertThatIllegalStateException().isThrownBy(() -> new ServiceTokenProperties("order-service", "s",
                "${OMS_SERVICE_TOKEN_URI}", null, null).validate()).withMessageContaining("OMS_SERVICE_TOKEN_URI");
        assertThatIllegalStateException().isThrownBy(() -> new ServiceTokenProperties("order-service",
                "${ORDER_SERVICE_CLIENT_SECRET}", URI, null, null).validate())
                .withMessageContaining("ORDER_SERVICE_CLIENT_SECRET");
    }

    @Test
    @DisplayName("blank, no http URL, a zero timeout → refused; no message and no toString shows the secret")
    void refusedWithoutTheSecret() {
        for (ServiceTokenProperties p : new ServiceTokenProperties[]{
                new ServiceTokenProperties("order-service", "TOPSECRET", " ", null, null),
                new ServiceTokenProperties("order-service", "TOPSECRET", "idp/token", null, null),
                new ServiceTokenProperties("order-service", "TOPSECRET", "ftp://idp/token", null, null),
                new ServiceTokenProperties("", "TOPSECRET", URI, null, null),
                new ServiceTokenProperties("order-service", "TOPSECRET", URI, Duration.ZERO, null),
                new ServiceTokenProperties("order-service", "TOPSECRET", URI, null, Duration.ofSeconds(-1))}) {
            assertThatIllegalStateException().isThrownBy(p::validate)
                    .withMessageStartingWith("app.clients.service-token.")
                    .satisfies(e -> assertThat(e.getMessage()).doesNotContain("TOPSECRET"));
            assertThat(p.toString()).doesNotContain("TOPSECRET");
        }
        assertThatIllegalStateException().isThrownBy(() -> new ServiceTokenProperties("order-service", " ", URI, null,
                null).validate()).withMessageContaining("client-secret");
    }
}
