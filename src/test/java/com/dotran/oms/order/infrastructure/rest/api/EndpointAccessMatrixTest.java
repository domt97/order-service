package com.dotran.oms.order.infrastructure.rest.api;

import com.dotran.oms.core.logging.MdcProperties;
import com.dotran.oms.core.rest.GlobalExceptionHandler;
import com.dotran.oms.core.rest.logging.RequestLoggingProperties;
import com.dotran.oms.order.application.usecase.checkout.ExpireCheckoutUseCase;
import com.dotran.oms.order.application.usecase.delivery.QuoteDeliveryUseCase;
import com.dotran.oms.order.application.usecase.order.AcceptOrderUseCase;
import com.dotran.oms.order.application.usecase.order.AdvanceOrderUseCase;
import com.dotran.oms.order.application.usecase.order.GetStoreOrderUseCase;
import com.dotran.oms.order.application.usecase.order.ListStoreOrdersUseCase;
import com.dotran.oms.order.application.usecase.order.RejectOrderUseCase;
import com.dotran.oms.order.infrastructure.rest.exception.OrderExceptionHandler;
import com.dotran.oms.order.infrastructure.rest.mapper.CheckoutOutcomeRestMapper;
import com.dotran.oms.order.infrastructure.rest.mapper.StoreOrderRestMapper;
import com.dotran.oms.order.infrastructure.security.SecurityConfig;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Every handler of the service's controllers has a decided access, and an AUTHENTICATED one answers 401 without a
 * token. A new endpoint fails here until its access is decided. What this does not prove: that the store guard runs
 * on each handler (the four service tests and StoreOrderTenancyIT do).
 */
@WebMvcTest(properties = {
        "oms.security.issuer-uri=http://idp.test/realms/oms",
        "oms.security.jwk-set-uri=http://idp.test/realms/oms/certs"
}, includeFilters = @ComponentScan.Filter(type = FilterType.REGEX, pattern = "com\\.dotran\\.oms\\.order\\.infrastructure\\.rest\\..*Controller"))
@Import({SecurityConfig.class, StoreOrderRestMapper.class, CheckoutOutcomeRestMapper.class,
         OrderExceptionHandler.class, GlobalExceptionHandler.class,
        MdcProperties.class, RequestLoggingProperties.class})
@DisplayName("Endpoint access matrix")
class EndpointAccessMatrixTest {

    enum Access {
        /** A user token in every mode, then the store guard. */
        AUTHENTICATED,
        /** A user token: the token's own customer, no id in the path. */
        CUSTOMER,
        /** A service token of a client named for the path (app.security.internal-access). */
        INTERNAL
    }

    private static final Map<String, Access> EXPECTED = new TreeMap<>(Map.ofEntries(
            Map.entry("POST /internal/v1/order/customers/{customerId}/checkouts/by-key/expire", Access.INTERNAL),
            Map.entry("POST /v1/order/me/delivery-quotes", Access.CUSTOMER),
            Map.entry("GET /v1/order/me/orders", Access.CUSTOMER),
            Map.entry("GET /v1/order/me/orders/{orderId}", Access.CUSTOMER),
            Map.entry("POST /v1/order/me/orders/{orderId}/cancel", Access.CUSTOMER),
            Map.entry("GET /v1/order/merchants/{merchantId}/stores/{storeId}/orders", Access.AUTHENTICATED),
            Map.entry("GET /v1/order/merchants/{merchantId}/stores/{storeId}/orders/{orderId}", Access.AUTHENTICATED),
            Map.entry("POST /v1/order/merchants/{merchantId}/stores/{storeId}/orders/{orderId}/accept", Access.AUTHENTICATED),
            Map.entry("POST /v1/order/merchants/{merchantId}/stores/{storeId}/orders/{orderId}/reject", Access.AUTHENTICATED),
            Map.entry("POST /v1/order/merchants/{merchantId}/stores/{storeId}/orders/{orderId}/prepare", Access.AUTHENTICATED),
            Map.entry("POST /v1/order/merchants/{merchantId}/stores/{storeId}/orders/{orderId}/ready", Access.AUTHENTICATED)));

    @Autowired private MockMvc mvc;
    @Autowired @Qualifier("requestMappingHandlerMapping") private RequestMappingHandlerMapping mappings;
    @MockBean private ListStoreOrdersUseCase listOrders;
    @MockBean private GetStoreOrderUseCase getOrder;
    @MockBean private AcceptOrderUseCase acceptOrder;
    @MockBean private RejectOrderUseCase rejectOrder;
    @MockBean private AdvanceOrderUseCase advanceOrder;
    @MockBean private ExpireCheckoutUseCase expireCheckout;
    @MockBean private QuoteDeliveryUseCase quoteDelivery;
    @MockBean private com.dotran.oms.order.application.usecase.order.ListCustomerOrdersUseCase listCustomerOrders;
    @MockBean private com.dotran.oms.order.application.usecase.order.GetCustomerOrderUseCase getCustomerOrder;
    @MockBean private com.dotran.oms.order.application.usecase.order.CancelOrderUseCase cancelOrder;

    @Test
    @DisplayName("every handler of the application's controllers has exactly one decided access")
    void everyHandlerHasAnAccess() {
        TreeSet<String> actual = new TreeSet<>();
        for (Map.Entry<RequestMappingInfo, HandlerMethod> e : mappings.getHandlerMethods().entrySet()) {
            if (!e.getValue().getBeanType().getPackageName().startsWith("com.dotran.oms.order")) {
                continue;
            }
            for (var method : e.getKey().getMethodsCondition().getMethods()) {
                for (String pattern : e.getKey().getPatternValues()) {
                    actual.add(method + " " + pattern);
                }
            }
        }
        assertThat(actual).containsExactlyInAnyOrderElementsOf(EXPECTED.keySet());
    }

    @Test
    @DisplayName("every handler answers 401 without a token")
    void authenticatedNeedsToken() throws Exception {
        for (String key : EXPECTED.keySet()) {
            String[] parts = key.split(" ", 2);
            String path = parts[1].replaceAll("\\{[^}]+}", UUID.randomUUID().toString());
            mvc.perform(request(HttpMethod.valueOf(parts[0]), path)).andExpect(status().isUnauthorized());
        }
    }
}
