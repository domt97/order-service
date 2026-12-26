package com.dotran.oms.order.infrastructure.client;

import com.dotran.oms.order.application.client.OrderQuoteClient;
import com.dotran.oms.order.application.dto.quote.OrderQuote;
import com.dotran.oms.order.application.dto.quote.QuoteResult;
import com.dotran.oms.order.application.dto.quote.StoreAddress;
import com.dotran.oms.order.infrastructure.client.dto.OrderQuoteRequest;
import com.dotran.oms.order.infrastructure.client.dto.OrderQuoteResponse;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClient.RequestHeadersSpec.ConvertibleClientHttpResponse;
import org.springframework.web.client.RestClientException;

import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.util.Locale;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

/**
 * stores-service's internal order-quote ({@code POST /internal/v1/store/merchants/{merchantId}/stores/{storeId}/order-quote}).
 * Built on the injected {@code RestClient.Builder}, so oms-core sends the MDC requestId as X-Request-Id. Spring 6.1 has
 * no per-request timeout: each call gets its own {@link SimpleClientHttpRequestFactory} with connect = min(connect-timeout,
 * time left) and read = min(read-timeout, time left). Its read timeout is the socket timeout, so it bounds every read,
 * the response body included (the JDK HttpClient factory's timeout ends when the headers arrive, so a body that stalls
 * after them would block the listener without a limit).
 * <p>
 * Every call carries order-service's own token ({@link ServiceTokenClient}), set on the request and never on the shared
 * builder. At most two attempts, if time is left: the second after a connection failure, a 5xx, no token, or a 401 (the
 * refused token is dropped first). Without a token stores-service is not called.
 */
@Component
@Slf4j
public class StoresOrderQuoteClient implements OrderQuoteClient {

    static final String PATH = "/internal/v1/store/merchants/{merchantId}/stores/{storeId}/order-quote";
    static final Duration MIN_CALL_TIME = Duration.ofMillis(100);
    /** stores-service's code for "no free place for another quote" (integration.md). */
    static final String BUSY = "ORDER_QUOTE_BUSY";

    private final RestClient.Builder builder;
    private final StoresClientProperties properties;
    private final ServiceTokenClient serviceToken;

    public StoresOrderQuoteClient(RestClient.Builder builder, StoresClientProperties properties,
                                  ServiceTokenClient serviceToken) {
        this.builder = builder;
        this.properties = properties;
        this.serviceToken = serviceToken;
    }

    @Override
    public QuoteResult quote(UUID merchantId, UUID storeId, List<String> skus, Duration timeLeft) {
        long deadline = System.nanoTime() + timeLeft.toNanos();
        Attempt first = attempt(merchantId, storeId, skus, deadline);
        if (!first.retry() || left(deadline).compareTo(MIN_CALL_TIME) < 0) {
            return first.result();
        }
        return attempt(merchantId, storeId, skus, deadline).result();
    }

    private Attempt attempt(UUID merchantId, UUID storeId, List<String> skus, long deadline) {
        if (left(deadline).compareTo(MIN_CALL_TIME) < 0) {
            return new Attempt(new QuoteResult.Unavailable("no time left"), false);
        }
        String token = serviceToken.token(left(deadline)).orElse(null);
        if (token == null) {
            return new Attempt(new QuoteResult.Unavailable("no service token"), true);
        }
        Duration timeLeft = left(deadline); // the token may have taken some
        if (timeLeft.compareTo(MIN_CALL_TIME) < 0) {
            return new Attempt(new QuoteResult.Unavailable("no time left"), false);
        }
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(min(properties.connectTimeout(), timeLeft));
        factory.setReadTimeout(min(properties.readTimeout(), timeLeft));
        RestClient client = builder.clone().baseUrl(properties.baseUrl()).requestFactory(factory).build();
        try {
            return client.post()
                    .uri(PATH, merchantId, storeId)
                    .headers(headers -> headers.setBearerAuth(token))
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new OrderQuoteRequest(skus))
                    .exchange((request, response) -> {
                        HttpStatusCode status = response.getStatusCode();
                        if (status.value() == 404) {
                            return new Attempt(new QuoteResult.NotFound(), false);
                        }
                        if (status.value() == 400) {
                            log.error("order-quote answered 400 for storeId={}: our request is wrong", storeId);
                            return new Attempt(new QuoteResult.BadRequest(), false);
                        }
                        if (status.value() == 503 && isBusy(response)) {
                            return new Attempt(new QuoteResult.Busy(), true);
                        }
                        if (status.is5xxServerError()) {
                            return new Attempt(new QuoteResult.Unavailable("HTTP " + status.value()), true);
                        }
                        if (status.value() == 401) {
                            // Also when the signing keys were changed: a new token may pass.
                            serviceToken.refused(token);
                            log.error("order-quote refused our service token (401) for storeId={}", storeId);
                            return new Attempt(new QuoteResult.Unavailable("HTTP 401"), true);
                        }
                        if (!status.is2xxSuccessful()) {
                            log.error("order-quote answered {} for storeId={}", status.value(), storeId);
                            return new Attempt(new QuoteResult.Unavailable("HTTP " + status.value()), false);
                        }
                        OrderQuoteResponse body = response.bodyTo(OrderQuoteResponse.class);
                        return new Attempt(toResult(body, storeId), false);
                    });
        } catch (ResourceAccessException e) {
            boolean connect = isConnectFailure(e);
            return new Attempt(new QuoteResult.Unavailable(connect ? "connection failed"
                    : isTimeout(e) ? "read timeout" : "I/O error"), connect);
        } catch (RestClientException | IllegalArgumentException e) {
            log.error("order-quote answer unreadable for storeId={}: {}", storeId, e.getClass().getSimpleName());
            return new Attempt(new QuoteResult.Unavailable("unreadable answer"), false);
        }
    }

    private static QuoteResult toResult(OrderQuoteResponse body, UUID storeId) {
        if (body == null || body.open() == null || body.store() == null) {
            log.error("order-quote answer without store/open for storeId={}", storeId);
            return new QuoteResult.Unavailable("unreadable answer");
        }
        List<OrderQuote.SkuQuote> skus = body.skus() == null ? List.of() : body.skus().stream()
                .map(s -> new OrderQuote.SkuQuote(s.sku(), s.found(), s.productId(), s.status(), s.productStatus(),
                        s.currency(), s.productName(), s.skuName(), s.price()))
                .toList();
        return new QuoteResult.Ok(new OrderQuote(body.merchantStatus(), body.store().currency(), body.open(),
                body.reasons(), skus, body.store().code(), body.store().timeZone(), body.localDate(),
                body.store().maxOrdersPerDay(),
                // A missing flag means staff accept by hand: never accept an order without the store saying so.
                Boolean.TRUE.equals(body.store().autoAcceptOrder()), body.store().preparationTimeMinutes(),
                body.store().name(), address(body.store().address())));
    }

    private static StoreAddress address(OrderQuoteResponse.Address a) {
        return a == null ? null : new StoreAddress(a.addressLine1(), a.addressLine2(), a.ward(), a.district(),
                a.province(), a.city(), a.country(), a.postalCode());
    }

    /** Tells "no free place" from the other 503s by the code in the body; a body that cannot be read is another 503. */
    private static boolean isBusy(ConvertibleClientHttpResponse response) {
        try {
            Refusal refusal = response.bodyTo(Refusal.class);
            return refusal != null && BUSY.equals(refusal.code());
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Refused, no route, or the connect timeout (a SocketTimeoutException whose message names the connect). */
    private static boolean isConnectFailure(Throwable e) {
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (cause instanceof ConnectException || cause instanceof NoRouteToHostException) {
                return true;
            }
            if (cause instanceof SocketTimeoutException && cause.getMessage() != null
                    && cause.getMessage().toLowerCase(Locale.ROOT).contains("connect")) {
                return true;
            }
        }
        return false;
    }

    /** A read (socket) timeout, headers or body. */
    private static boolean isTimeout(Throwable e) {
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (cause instanceof SocketTimeoutException) {
                return true;
            }
        }
        return false;
    }

    private static Duration left(long deadlineNanos) {
        return Duration.ofNanos(Math.max(0, deadlineNanos - System.nanoTime()));
    }

    private static Duration min(Duration a, Duration b) {
        return a.compareTo(b) <= 0 ? a : b;
    }

    private record Attempt(QuoteResult result, boolean retry) {
    }

    /** The part of an ErrorResponse that is read. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    record Refusal(String code) {
    }
}
