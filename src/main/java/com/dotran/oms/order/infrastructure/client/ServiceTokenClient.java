package com.dotran.oms.order.infrastructure.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;

/**
 * order-service's own token for other services' {@code /internal} paths (ADR 0008): the client-credentials grant of the
 * identity provider, audience {@code oms-internal}. Fetched when a call needs it and kept in memory until it ends.
 * <ul>
 *   <li>From {@link #RENEW_BEFORE} before the end a caller renews it. While the held token is valid nobody waits for
 *       another caller's renewal, and after a failed one the next is tried {@link #RENEWAL_PAUSE} later, so a slow
 *       identity provider cannot use up the quote budget of a checkout.</li>
 *   <li>Without a valid token one caller fetches and the others wait for it, never longer than their time left.</li>
 *   <li>A fetch ends after {@code call-timeout} as a whole, body included: the JDK {@link HttpClient} call is cancelled
 *       (a blocking {@code HttpURLConnection} read could only be limited per read).</li>
 * </ul>
 * The secret travels in the Basic header, never in a body. Nothing here logs a header, a body or an exception message.
 */
@Component
@Slf4j
public class ServiceTokenClient {

    static final Duration RENEW_BEFORE = Duration.ofSeconds(30);
    static final Duration RENEWAL_PAUSE = Duration.ofSeconds(5);
    static final String FAILURES = "order.service.token.failures";

    private record Held(String token, Instant expiresAt) {

        private boolean validAt(Instant now) {
            return now.isBefore(expiresAt);
        }

        private boolean freshAt(Instant now) {
            return now.isBefore(expiresAt.minus(RENEW_BEFORE));
        }

        @Override
        public String toString() {
            return "Held[redacted]";
        }
    }

    private final ServiceTokenProperties properties;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final Counter failures;
    private final HttpClient http;
    private final String authorization;

    private final AtomicReference<Held> held = new AtomicReference<>();
    private final ReentrantLock fetching = new ReentrantLock();
    private volatile Instant noRenewalBefore = Instant.MIN;

    public ServiceTokenClient(ServiceTokenProperties properties, ObjectMapper objectMapper, Clock clock,
                              MeterRegistry registry) {
        requireNoJdkClientLogging(System.getProperties());
        properties.validate();
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.failures = Counter.builder(FAILURES)
                .description("Failed fetches of order-service's own token for internal calls").register(registry);
        this.http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER)
                .proxy(HttpClient.Builder.NO_PROXY) // the secret goes to the identity provider only
                .connectTimeout(properties.connectTimeout()).build();
        // Both parts form-encoded before Base64 (RFC 6749, 2.3.1); Spring's setBasicAuth does not do that.
        this.authorization = "Basic " + Base64.getEncoder().encodeToString((encode(properties.clientId()) + ":"
                + encode(properties.clientSecret())).getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Fails the startup when the JDK HTTP client's own logging is switched on: it logs headers past logback, so no logger
     * level can stop it.
     */
    static void requireNoJdkClientLogging(Properties system) {
        for (String property : new String[]{"jdk.httpclient.HttpClient.log", "jdk.internal.httpclient.debug"}) {
            if (system.getProperty(property) != null) {
                throw new IllegalStateException("System property " + property + " must not be set in order-service");
            }
        }
    }

    /**
     * A token that is valid now, or empty when none could be had.
     *
     * @param timeLeft no wait and no fetch lasts longer
     */
    Optional<String> token(Duration timeLeft) {
        Held now = held.get();
        if (now == null || !now.validAt(clock.instant())) {
            return firstToken(timeLeft);
        }
        if (now.freshAt(clock.instant()) || clock.instant().isBefore(noRenewalBefore) || !fetching.tryLock()) {
            return Optional.of(now.token());
        }
        try {
            Held current = held.get();
            // Half the time at most: the call this token is for needs the rest.
            if (current != null && !current.freshAt(clock.instant()) && !fetch(timeLeft.dividedBy(2))) {
                noRenewalBefore = clock.instant().plus(RENEWAL_PAUSE);
            }
        } finally {
            fetching.unlock();
        }
        return valid();
    }

    /** A service answered 401 to this token: never use it again. A newer one that has replaced it meanwhile stays. */
    void refused(String token) {
        Held now = held.get();
        if (now != null && now.token().equals(token)) {
            held.compareAndSet(now, null);
        }
    }

    private Optional<String> firstToken(Duration timeLeft) {
        long deadline = System.nanoTime() + timeLeft.toNanos();
        try {
            if (!fetching.tryLock(timeLeft.toNanos(), TimeUnit.NANOSECONDS)) {
                return valid();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        }
        try {
            if (valid().isEmpty()) {
                fetch(Duration.ofNanos(deadline - System.nanoTime()));
            }
            return valid();
        } finally {
            fetching.unlock();
        }
    }

    private Optional<String> valid() {
        Held now = held.get();
        return now != null && now.validAt(clock.instant()) ? Optional.of(now.token()) : Optional.empty();
    }

    /** Replaces the held token, or leaves it as it is and answers false. */
    private boolean fetch(Duration timeLeft) {
        Duration limit = timeLeft.compareTo(properties.callTimeout()) < 0 ? timeLeft : properties.callTimeout();
        if (limit.toMillis() < 1) {
            return false;
        }
        Instant asked = clock.instant();
        CompletableFuture<HttpResponse<byte[]>> call = http.sendAsync(
                HttpRequest.newBuilder(URI.create(properties.uri())).timeout(limit)
                        .header("Authorization", authorization).header("Accept", "application/json")
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .POST(HttpRequest.BodyPublishers.ofString("grant_type=client_credentials")).build(),
                HttpResponse.BodyHandlers.ofByteArray());
        try {
            HttpResponse<byte[]> answer = call.get(limit.toMillis(), TimeUnit.MILLISECONDS);
            if (answer.statusCode() != 200) {
                return failed("HTTP " + answer.statusCode());
            }
            JsonNode body = objectMapper.readTree(answer.body());
            String token = body.path("access_token").asText("");
            long seconds = body.path("expires_in").asLong(0);
            if (token.isBlank() || seconds <= 0) {
                return failed("an answer without a usable token");
            }
            held.set(new Held(token, asked.plusSeconds(seconds)));
            return true;
        } catch (TimeoutException e) {
            call.cancel(true);
            return failed("no answer in time");
        } catch (InterruptedException e) {
            call.cancel(true);
            Thread.currentThread().interrupt();
            return failed("interrupted");
        } catch (ExecutionException e) {
            return failed(e.getCause().getClass().getSimpleName());
        } catch (IOException e) {
            return failed("an answer that is not JSON"); // its message quotes the answer
        }
    }

    private boolean failed(String why) {
        failures.increment();
        log.error("Service token not fetched ({}); a valid one is held: {}", why, valid().isPresent());
        return false;
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
