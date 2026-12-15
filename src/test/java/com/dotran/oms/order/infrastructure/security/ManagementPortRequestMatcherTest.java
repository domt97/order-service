package com.dotran.oms.order.infrastructure.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("ManagementPortRequestMatcher")
class ManagementPortRequestMatcherTest {

    private static MockHttpServletRequest on(int localPort, int headerPort) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/actuator/health");
        request.setLocalPort(localPort);
        request.setServerPort(headerPort); // what Host / X-Forwarded-Port would claim
        return request;
    }

    @Test
    @DisplayName("matches only the socket port that equals local.management.port; the Host port is ignored")
    void socketPortOnly() {
        MockEnvironment env = new MockEnvironment().withProperty("local.management.port", "9068")
                .withProperty("local.server.port", "8068");
        ManagementPortRequestMatcher matcher = new ManagementPortRequestMatcher(env);
        assertThat(matcher.matches(on(9068, 9068))).isTrue();
        assertThat(matcher.matches(on(9068, 443))).isTrue();
        assertThat(matcher.matches(on(8068, 9068))).as("spoofed Host: …:9068 on the main port").isFalse();
        assertThat(matcher.matches(on(8068, 8068))).isFalse();
    }

    @Test
    @DisplayName("fails closed: no management port known, or the same as the main port → never matches")
    void failsClosed() {
        assertThat(new ManagementPortRequestMatcher(new MockEnvironment()).matches(on(9068, 9068))).isFalse();
        assertThat(new ManagementPortRequestMatcher(new MockEnvironment().withProperty("local.management.port", "0"))
                .matches(on(0, 0))).isFalse();
        MockEnvironment same = new MockEnvironment().withProperty("local.management.port", "8068")
                .withProperty("local.server.port", "8068");
        assertThat(new ManagementPortRequestMatcher(same).matches(on(8068, 8068))).isFalse();
    }

    @Test
    @DisplayName("the port is read per request: a management port known only after start is honoured")
    void readPerRequest() {
        MockEnvironment env = new MockEnvironment();
        ManagementPortRequestMatcher matcher = new ManagementPortRequestMatcher(env);
        assertThat(matcher.matches(on(51234, 51234))).isFalse();
        env.setProperty("local.management.port", "51234");
        env.setProperty("local.server.port", "51233");
        assertThat(matcher.matches(on(51234, 51234))).isTrue();
    }
}
