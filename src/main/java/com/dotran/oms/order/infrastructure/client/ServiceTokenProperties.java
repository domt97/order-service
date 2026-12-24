package com.dotran.oms.order.infrastructure.client;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;

/**
 * {@code app.clients.service-token}: how order-service gets its own token for other services' {@code /internal} paths
 * (ADR 0008). Not checked while binding: Spring Boot's report of a failed binding prints the value of a setting.
 */
@ConfigurationProperties("app.clients.service-token")
public record ServiceTokenProperties(String clientId, String clientSecret, String uri, Duration connectTimeout,
                                     Duration callTimeout) {

    public ServiceTokenProperties {
        connectTimeout = connectTimeout == null ? Duration.ofSeconds(1) : connectTimeout;
        callTimeout = callTimeout == null ? Duration.ofSeconds(2) : callTimeout;
    }

    /** Stops the startup on a missing or wrong value; the message names the setting, never a value. */
    void validate() {
        require(isHttpUrl(uri), "uri (OMS_SERVICE_TOKEN_URI)");
        require(isSet(clientId), "client-id");
        require(isSet(clientSecret), "client-secret (ORDER_SERVICE_CLIENT_SECRET)");
        require(isPositive(connectTimeout), "connect-timeout");
        require(isPositive(callTimeout), "call-timeout");
    }

    /** An environment variable that is not set stays in the value as the text {@code ${NAME}}. */
    private static boolean isSet(String value) {
        return value != null && !value.isBlank() && !value.contains("${");
    }

    private static boolean isHttpUrl(String value) {
        if (!isSet(value)) {
            return false;
        }
        try {
            URI parsed = new URI(value);
            return ("http".equals(parsed.getScheme()) || "https".equals(parsed.getScheme())) && parsed.getHost() != null;
        } catch (URISyntaxException e) {
            return false;
        }
    }

    private static boolean isPositive(Duration value) {
        return !value.isNegative() && !value.isZero();
    }

    private static void require(boolean ok, String setting) {
        if (!ok) {
            throw new IllegalStateException("app.clients.service-token." + setting + " is missing or invalid");
        }
    }

    @Override
    public String toString() {
        return "ServiceTokenProperties[clientId=" + clientId + ", uri=" + uri + ", clientSecret=redacted]";
    }
}
