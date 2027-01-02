package com.dotran.oms.order;

import com.dotran.oms.order.support.PostgresIT;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.io.ByteArrayInputStream;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The real two-port wiring, which MockMvc cannot build (a deliberate departure from sa-testing-strategy rule 8: random
 * ports): the whole application on a random main port and a random management port. Spring Boot applies the parent's
 * security filter chain to the management context, so the assertions tell "the chain runs there" from "it does not":
 * on the management port an unknown path is 401 (not 404) and a garbage bearer token 401; health and metrics are 200;
 * any other actuator endpoint 401. On the main port actuator is 401 and the store's orders need a token. The Kafka
 * listeners are off; the scheduled jobs run against the empty database. The issuer and JWK URIs are dummies: no
 * well-formed token is sent (it would make the service fetch keys, a 503), so nothing is fetched.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "management.server.port=0",
        "oms.security.issuer-uri=http://idp.invalid/realms/oms",
        "oms.security.jwk-set-uri=http://idp.invalid/realms/oms/certs",
        "app.clients.service-token.uri=http://idp.invalid/realms/oms/token",
        "app.clients.service-token.client-secret=not-used",
        "app.kafka.place-checkout.enabled=false",
        "app.kafka.stock-replies.enabled=false",
        "app.kafka.merchant-members.enabled=false",
        // This context stays open: a second run of its jobs would take rows of the tests that follow, or deadlock with
        // their TRUNCATE. Every job's delay belongs here.
        "app.stock.job-delay=PT1H",
        "app.acceptance.job.delay=PT1H",
        "app.delivery.job.delay=PT1H",
        // The quotes are off as committed and there is no delivery partner: the service starts all the same.
        "app.delivery-quotes.purge.delay=PT1H",
        "app.delivery-quotes.purge.initial-delay=PT1H"
})
@DisplayName("Management port (real servers)")
@org.junit.jupiter.api.extension.ExtendWith(org.springframework.boot.test.system.OutputCaptureExtension.class)
class ManagementPortIT {

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", PostgresIT::ordersUrl);
        registry.add("spring.datasource.username", () -> PostgresIT.postgres().getUsername());
        registry.add("spring.datasource.password", () -> PostgresIT.postgres().getPassword());
    }

    @LocalServerPort
    private int serverPort;
    @LocalManagementPort
    private int managementPort;

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    private int status(int port, String path, String authorization) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(10)).GET();
        if (authorization != null) {
            request.header("Authorization", authorization);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    @Test
    @DisplayName("management port: health and metrics 200; /nope 401 (the chain runs here); garbage bearer 401; /actuator/env 401")
    void managementPort() throws Exception {
        assertThat(managementPort).isNotEqualTo(serverPort);
        assertThat(status(managementPort, "/actuator/health", null)).isEqualTo(200);
        assertThat(status(managementPort, "/actuator/metrics", null)).isEqualTo(200);
        assertThat(status(managementPort, "/actuator/metrics/order.access.denied", null)).isEqualTo(200);
        assertThat(status(managementPort, "/actuator/metrics/order.service.token.failures", null)).isEqualTo(200);
        assertThat(status(managementPort, "/actuator/metrics/order.checkout.expired", null)).isEqualTo(200);
        assertThat(status(managementPort, "/actuator/metrics/order.delivery.quotes", null)).isEqualTo(200);
        assertThat(status(managementPort, "/nope", null)).isEqualTo(401);
        assertThat(status(managementPort, "/actuator/health", "Bearer garbage")).isEqualTo(401);
        assertThat(status(managementPort, "/actuator/env", null)).isEqualTo(401);
    }

    /** Real Tomcat. */
    @Test
    @DisplayName("an address sent as a form or multipart: 415 before security; JSON and no content type go on")
    void addressAsForm(CapturedOutput output) throws Exception {
        String multipart = "--b\r\nContent-Disposition: form-data; name=\"line1\"\r\n\r\n81 Zed Street\r\n--b--\r\n";
        String json = "{\"address\":{\"line1\":\"81 Zed Street\"}}";
        for (String[] call : new String[][]{{"application/x-www-form-urlencoded", json},
                {"application/x-www-form-urlencoded; charset=UTF-8", "line1=81+Zed+Street"},
                {"Application/X-WWW-Form-Urlencoded", json}, {"multipart/form-data; boundary=b", multipart},
                {"multipart/mixed; boundary=b", multipart}, {"text/plain", json}, {"nonsense", json}}) {
            assertThat(post(call[0], call[1])).as(call[0]).isEqualTo(415);
        }
        assertThat(post("application/json; charset=utf-8", json)).as("JSON goes on to security").isEqualTo(401);
        assertThat(post(null, json)).as("no content type goes on to security").isEqualTo(401);
        assertThat(output.getAll()).doesNotContain("Zed");
    }

    @Test
    @DisplayName("a body above 16 KB: 413 before security, with a length and chunked; 16 KB goes on; the query is in no log line")
    void bodySize(CapturedOutput output) throws Exception {
        for (boolean chunked : new boolean[]{false, true}) {
            for (int size : new int[]{16_384, 16_385}) {
                byte[] body = "x".repeat(size).getBytes(StandardCharsets.US_ASCII);
                HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + serverPort
                                + "/v1/order/me/delivery-quotes?line1=81+Zed+Street")).version(HttpClient.Version.HTTP_1_1)
                        .timeout(Duration.ofSeconds(10)).header("Content-Type", "application/json")
                        .POST(chunked ? HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(body))
                                : HttpRequest.BodyPublishers.ofByteArray(body)).build();
                assertThat(http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode())
                        .as("%d bytes, chunked=%s", size, chunked).isEqualTo(size > 16_384 ? 413 : 401);
            }
        }
        assertThat(output.getAll()).contains("POST /v1/order/me/delivery-quotes 413").doesNotContain("Zed");
    }

    private int post(String contentType, String body) throws Exception {
        HttpRequest.Builder request = HttpRequest
                .newBuilder(URI.create("http://localhost:" + serverPort + "/v1/order/me/delivery-quotes"))
                .timeout(Duration.ofSeconds(10)).POST(HttpRequest.BodyPublishers.ofString(body));
        if (contentType != null) {
            request.header("Content-Type", contentType);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    @Test
    @DisplayName("main port: actuator 401 exactly; the store's orders 401 without a token")
    void mainPort() throws Exception {
        assertThat(status(serverPort, "/actuator/health", null)).isEqualTo(401);
        assertThat(status(serverPort, "/actuator/metrics", null)).isEqualTo(401);
        assertThat(status(serverPort, "/v1/order/merchants/" + java.util.UUID.randomUUID() + "/stores/"
                + java.util.UUID.randomUUID() + "/orders?status=PLACED", null)).isEqualTo(401);
    }
}
