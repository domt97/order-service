package com.dotran.oms.order.infrastructure.rest.internal;

import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.core.exception.NotFoundException;
import com.dotran.oms.core.logging.MdcProperties;
import com.dotran.oms.core.rest.GlobalExceptionHandler;
import com.dotran.oms.core.rest.logging.RequestLoggingProperties;
import com.dotran.oms.order.application.command.checkout.ExpireCheckoutCmd;
import com.dotran.oms.order.application.dto.checkout.CheckoutOutcome;
import com.dotran.oms.order.application.usecase.checkout.ExpireCheckoutUseCase;
import com.dotran.oms.order.common.id.CartId;
import com.dotran.oms.order.common.id.CheckoutId;
import com.dotran.oms.order.domain.enums.CheckoutStatus;
import com.dotran.oms.order.domain.enums.RejectionCode;
import com.dotran.oms.order.domain.valueobject.RejectionReason;
import com.dotran.oms.order.infrastructure.rest.exception.OrderExceptionHandler;
import com.dotran.oms.order.infrastructure.rest.mapper.CheckoutOutcomeRestMapper;
import com.dotran.oms.order.infrastructure.security.SecurityConfig;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.http.MediaType;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** With the committed {@code app.security.internal-access} list and the real security chains. */
@WebMvcTest(controllers = CheckoutExpiryInternalController.class, properties = {
        "oms.security.issuer-uri=http://idp.test/realms/oms",
        "oms.security.jwk-set-uri=http://idp.test/realms/oms/certs"
})
@Import({SecurityConfig.class, CheckoutOutcomeRestMapper.class, OrderExceptionHandler.class,
        GlobalExceptionHandler.class, MdcProperties.class, RequestLoggingProperties.class})
@DisplayName("by-key/expire: access, validation, answers")
class CheckoutExpiryInternalControllerTest {

    private static final UUID CUSTOMER = UUID.randomUUID();
    private static final UUID CART = UUID.randomUUID();
    private static final CheckoutId CHECKOUT = CheckoutId.newId();

    @Autowired private MockMvc mvc;
    @MockBean private ExpireCheckoutUseCase expireCheckout;

    private static JwtRequestPostProcessor service(String client) {
        return jwt().jwt(j -> j.subject("service-account-" + client).audience(List.of("oms-internal"))
                .claim("azp", client));
    }

    private static MockHttpServletRequestBuilder call(String customerId, String body) {
        return post("/internal/v1/order/customers/" + customerId + "/checkouts/by-key/expire")
                .contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private static String body(String cartVersion) {
        return "{\"cartId\":\"" + CART + "\",\"cartVersion\":" + cartVersion + "}";
    }

    private static MockHttpServletRequestBuilder valid() {
        return call(CUSTOMER.toString(), body("3"));
    }

    private void answers(CheckoutStatus status, List<CheckoutOutcome.PlacedOrder> orders,
                         List<RejectionReason> reasons) {
        when(expireCheckout.expire(any())).thenReturn(new CheckoutOutcome(status, CHECKOUT, orders, reasons));
    }

    @Test
    @DisplayName("no token → 401; another service, ops and a user's client → 403; no use case runs")
    void onlyCartService() throws Exception {
        mvc.perform(valid()).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        for (String client : List.of("order-service", "ops", "oms-gateway", "stores-service")) {
            mvc.perform(valid().with(service(client))).andExpect(status().isForbidden());
        }
        verifyNoInteractions(expireCheckout);
    }

    @Test
    @DisplayName("cart-service on an /internal path that is not listed → 403")
    void unlistedPath() throws Exception {
        for (String path : List.of("/internal/v1/order/x", "/internal/v1/order/customers/" + CUSTOMER + "/checkouts")) {
            mvc.perform(post(path).with(service("cart-service"))).andExpect(status().isForbidden());
        }
    }

    @Test
    @DisplayName("EXPIRED: exactly status, checkoutId, an empty orders and one reason without storeId and sku")
    void expired() throws Exception {
        answers(CheckoutStatus.EXPIRED, List.of(), List.of(RejectionReason.checkout(RejectionCode.EXPIRED)));
        mvc.perform(valid().with(service("cart-service"))).andExpect(status().isOk())
                .andExpect(content().json("{\"status\":\"EXPIRED\",\"checkoutId\":\"" + CHECKOUT.getValue()
                        + "\",\"orders\":[],\"reasons\":[{\"code\":\"EXPIRED\"}]}", true));
        verify(expireCheckout).expire(new ExpireCheckoutCmd(CustomerId.of(CUSTOMER), CartId.of(CART), 3));
    }

    @Test
    @DisplayName("PLACED: its orders and an empty reasons; REJECTED: a line's reason with storeId and sku; PENDING: both empty")
    void otherOutcomes() throws Exception {
        UUID order = UUID.randomUUID();
        UUID merchant = UUID.randomUUID();
        UUID store = UUID.randomUUID();
        answers(CheckoutStatus.PLACED,
                List.of(new CheckoutOutcome.PlacedOrder(order, merchant, store, "Q1_A-261121-001")), List.of());
        mvc.perform(valid().with(service("cart-service"))).andExpect(status().isOk())
                .andExpect(content().json(("{\"status\":\"PLACED\",\"checkoutId\":\"%s\",\"orders\":[{\"orderId\":\"%s\","
                        + "\"merchantId\":\"%s\",\"storeId\":\"%s\",\"orderNumber\":\"Q1_A-261121-001\"}],\"reasons\":[]}")
                        .formatted(CHECKOUT.getValue(), order, merchant, store), true));

        answers(CheckoutStatus.REJECTED, List.of(),
                List.of(RejectionReason.line(RejectionCode.INSUFFICIENT_STOCK, store, "TS-M")));
        mvc.perform(valid().with(service("cart-service"))).andExpect(status().isOk())
                .andExpect(content().json(("{\"status\":\"REJECTED\",\"checkoutId\":\"%s\",\"orders\":[],\"reasons\":["
                        + "{\"storeId\":\"%s\",\"sku\":\"TS-M\",\"code\":\"INSUFFICIENT_STOCK\"}]}")
                        .formatted(CHECKOUT.getValue(), store), true));

        answers(CheckoutStatus.REJECTED, List.of(), List.of(RejectionReason.feeChanged(store,
                new com.dotran.oms.order.domain.valueobject.DeliveryFee(new java.math.BigDecimal("30000"), "VND"))));
        mvc.perform(valid().with(service("cart-service"))).andExpect(status().isOk())
                .andExpect(content().json(("{\"status\":\"REJECTED\",\"checkoutId\":\"%s\",\"orders\":[],\"reasons\":["
                        + "{\"storeId\":\"%s\",\"code\":\"DELIVERY_FEE_CHANGED\","
                        + "\"deliveryFee\":{\"amount\":30000,\"currency\":\"VND\"}}]}")
                        .formatted(CHECKOUT.getValue(), store), true));

        answers(CheckoutStatus.PENDING, List.of(), List.of());
        mvc.perform(valid().with(service("cart-service"))).andExpect(status().isOk())
                .andExpect(content().json(("{\"status\":\"PENDING\",\"checkoutId\":\"%s\",\"orders\":[],"
                        + "\"reasons\":[]}").formatted(CHECKOUT.getValue()), true));
    }

    @ParameterizedTest
    @ValueSource(strings = {"-1", "3.7", "1000000000000000000", "9223372036854775808", "1e2147483647", "1e-2147483647",
            "null", "\"zz81\"", "[]"})
    @DisplayName("a cartVersion that is negative, not whole, too long, missing or no number → 400, never repeated")
    void badVersion(String version) throws Exception {
        refused(call(CUSTOMER.toString(), body(version)), version);
    }

    @Test
    @DisplayName("0 and the largest 18-digit version pass")
    void versionBounds() throws Exception {
        answers(CheckoutStatus.PENDING, List.of(), List.of());
        for (String version : List.of("0", "999999999999999999")) {
            mvc.perform(call(CUSTOMER.toString(), body(version)).with(service("cart-service")))
                    .andExpect(status().isOk());
            verify(expireCheckout).expire(new ExpireCheckoutCmd(CustomerId.of(CUSTOMER), CartId.of(CART),
                    Long.parseLong(version)));
        }
    }

    @Test
    @DisplayName("ids that are no UUID, a missing cartId, no body, broken JSON → 400, never repeated")
    void badIdsAndBody() throws Exception {
        String ok = body("3");
        refusedBody(call(CUSTOMER.toString(), "{\"cartId\":\"zz81\",\"cartVersion\":3}"));
        refusedBody(call(CUSTOMER.toString(), "{\"cartVersion\":3}"));
        refusedBody(call(CUSTOMER.toString(), ""));
        refusedBody(call(CUSTOMER.toString(), "{zz81"));
        String answer = mvc.perform(call("zz81", ok).with(service("cart-service"))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andReturn().getResponse().getContentAsString();
        // The path is part of every ErrorResponse; the message itself must not repeat the id.
        assertThat(answer.replaceAll("\"path\":\"[^\"]*\"", "")).doesNotContain("zz81");
        verifyNoInteractions(expireCheckout);
    }

    private void refusedBody(MockHttpServletRequestBuilder call) throws Exception {
        refused(call, "zz81");
    }

    private void refused(MockHttpServletRequestBuilder call, String input) throws Exception {
        String answer = mvc.perform(call.with(service("cart-service"))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andReturn().getResponse().getContentAsString();
        // Without the path (it has the customer id) and the time (digits); "null" and "[]" are
        // no text to look for: an ErrorResponse can hold both by itself.
        if (!input.equals("null") && !input.equals("[]")) {
            assertThat(answer.replaceAll("\"(path|timestamp)\":(\"[^\"]*\"|[0-9.]+)", ""))
                    .doesNotContain(input.replace("\"", ""));
        }
        verifyNoInteractions(expireCheckout);
    }

    @Test
    @DisplayName("another customer's key → 404; a placement holding the key → 503 ORDER_BUSY with Retry-After: 1")
    void notFoundAndBusy() throws Exception {
        when(expireCheckout.expire(any())).thenThrow(new NotFoundException("Checkout not found"));
        mvc.perform(valid().with(service("cart-service"))).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("Checkout not found"));

        org.mockito.Mockito.doThrow(new CannotAcquireLockException("lock", new SQLException("x", "55P03")))
                .when(expireCheckout).expire(any());
        mvc.perform(valid().with(service("cart-service"))).andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Retry-After", "1"))
                .andExpect(jsonPath("$.code").value("ORDER_BUSY"));
    }
}
