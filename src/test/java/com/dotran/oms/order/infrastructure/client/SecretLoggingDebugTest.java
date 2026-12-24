package com.dotran.oms.order.infrastructure.client;

import com.dotran.oms.order.application.dto.quote.QuoteResult;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.logging.LogLevel;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

import java.net.InetSocketAddress;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The shipped logging settings (application.yaml) with the root logger at DEBUG: real calls to a token endpoint and to
 * a stores-service stand-in, then neither the client secret nor a token may be in any log line. An empty context, so it
 * needs no database and runs in {@code ./gradlew test}: the integration job is not a required check.
 */
@SpringBootTest(classes = SecretLoggingDebugTest.Empty.class, webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = "logging.level.root=DEBUG")
@ExtendWith(OutputCaptureExtension.class)
@DisplayName("No secret in the logs, root at DEBUG")
class SecretLoggingDebugTest {

    private static final String JDK_CLIENT = "sun.net.www.protocol.http.HttpURLConnection";

    @Configuration
    static class Empty {
    }

    private final LoggingSystem logging = LoggingSystem.get(getClass().getClassLoader());

    @AfterEach
    void putThePinBack() {
        logging.setLogLevel(JDK_CLIENT, LogLevel.INFO);
    }

    @Test
    @DisplayName("quotes that pass, are refused or fail, with the pin: nothing; without the pin the header is there")
    void nothingLeaks(CapturedOutput output) throws Exception {
        run();
        assertThat(output.getAll()).as("the calls did happen, and DEBUG is on")
                .contains("order-quote refused our service token").contains("Service token not fetched")
                .contains("DEBUG");
        assertThat(output.getAll()).doesNotContain("Bearer ", "Basic ", "token-1", "token-2", "SECRET",
                Base64.getEncoder().encodeToString("order-service:s%25c%2Br%3Ae+t%26SECRET".getBytes()));

        // The control: the same calls do show the token once the logger is not held at INFO.
        logging.setLogLevel(JDK_CLIENT, LogLevel.DEBUG);
        run();
        assertThat(output.getAll()).contains("Bearer token-1");
    }

    private static void run() throws Exception {
        HttpServer stores = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        stores.createContext("/", exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.sendResponseHeaders(401, -1);
            exchange.close();
        });
        stores.start();
        try (StubTokenServer idp = new StubTokenServer()) {
            StoresOrderQuoteClient client = new StoresOrderQuoteClient(RestClient.builder(), new StoresClientProperties(
                    "http://127.0.0.1:" + stores.getAddress().getPort(), Duration.ofSeconds(1), Duration.ofSeconds(3)),
                    new ServiceTokenClient(idp.properties(Duration.ofSeconds(2)), new ObjectMapper(), Clock.systemUTC(),
                            new SimpleMeterRegistry()));
            assertThat(quote(client)).isInstanceOf(QuoteResult.Unavailable.class);
            idp.answer = (exchange, call) -> StubTokenServer.respond(exchange, 200, "token-1 SECRET is not JSON");
            assertThat(quote(client)).isInstanceOf(QuoteResult.Unavailable.class);
            idp.answer = (exchange, call) -> StubTokenServer.respond(exchange, 401, "{\"error\":\"SECRET\"}");
            assertThat(quote(client)).isInstanceOf(QuoteResult.Unavailable.class);
        } finally {
            stores.stop(0);
        }
    }

    private static QuoteResult quote(StoresOrderQuoteClient client) {
        return client.quote(UUID.randomUUID(), UUID.randomUUID(), List.of("TS-M"), Duration.ofSeconds(5));
    }
}
