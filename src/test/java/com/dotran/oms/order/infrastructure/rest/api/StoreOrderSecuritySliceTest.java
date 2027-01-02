package com.dotran.oms.order.infrastructure.rest.api;

import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.exception.NotFoundException;
import com.dotran.oms.core.logging.MdcProperties;
import com.dotran.oms.core.rest.GlobalExceptionHandler;
import com.dotran.oms.core.rest.logging.RequestLoggingProperties;
import com.dotran.oms.order.application.usecase.order.AcceptOrderUseCase;
import com.dotran.oms.order.application.usecase.order.AdvanceOrderUseCase;
import com.dotran.oms.order.application.usecase.order.GetStoreOrderUseCase;
import com.dotran.oms.order.application.usecase.order.ListStoreOrdersUseCase;
import com.dotran.oms.order.application.usecase.order.RejectOrderUseCase;
import com.dotran.oms.order.infrastructure.rest.exception.OrderExceptionHandler;
import com.dotran.oms.order.infrastructure.rest.mapper.StoreOrderRestMapper;
import com.dotran.oms.order.infrastructure.security.SecurityConfig;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The security chains of {@link SecurityConfig} with the committed modes (ENFORCE), through MockMvc: every store-order
 * path needs a user token; a service token is refused on /v1; the guard's 404 has the same body as a missing order;
 * other paths and actuator on the main port are denied; actuator passes only on the management port. {@code jwt()}
 * bypasses the decoder: issuer, audience and expiry are oms-core's tests. The real two-port wiring is ManagementPortIT.
 */
@WebMvcTest(controllers = StoreOrderController.class, properties = {
        "oms.security.issuer-uri=http://idp.test/realms/oms",
        "oms.security.jwk-set-uri=http://idp.test/realms/oms/certs"
})
@TestPropertySource(properties = {"local.management.port=9068", "local.server.port=8068"})
@Import({SecurityConfig.class, StoreOrderRestMapper.class, OrderExceptionHandler.class, GlobalExceptionHandler.class,
        MdcProperties.class, RequestLoggingProperties.class})
@DisplayName("Store-order endpoints: security slice")
class StoreOrderSecuritySliceTest {

    private static final UUID M = UUID.randomUUID();
    private static final UUID S = UUID.randomUUID();
    private static final UUID O = UUID.randomUUID();
    private static final String BASE = "/v1/order/merchants/" + M + "/stores/" + S + "/orders";

    @Autowired private MockMvc mvc;
    @MockBean private ListStoreOrdersUseCase listOrders;
    @MockBean private GetStoreOrderUseCase getOrder;
    @MockBean private AcceptOrderUseCase acceptOrder;
    @MockBean private RejectOrderUseCase rejectOrder;
    @MockBean private AdvanceOrderUseCase advanceOrder;

    private static JwtRequestPostProcessor user() {
        return jwt().jwt(j -> j.subject("kc-hoa").audience(List.of("oms-api")).claim("azp", "oms-gateway"));
    }

    private static RequestPostProcessor localPort(int port) {
        return request -> {
            request.setLocalPort(port);
            return request;
        };
    }

    private static List<MockHttpServletRequestBuilder> storeOrderCalls() {
        return List.of(get(BASE).param("status", "PLACED"), get(BASE + "/" + O), post(BASE + "/" + O + "/accept"),
                post(BASE + "/" + O + "/prepare"), post(BASE + "/" + O + "/ready"),
                post(BASE + "/" + O + "/reject").contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"OTHER\"}"));
    }

    @Test
    @DisplayName("no token → 401 UNAUTHENTICATED with WWW-Authenticate on all of them; no use case runs")
    void tokenRequired() throws Exception {
        for (MockHttpServletRequestBuilder call : storeOrderCalls()) {
            mvc.perform(call).andExpect(status().isUnauthorized())
                    .andExpect(header().string("WWW-Authenticate", "Bearer"))
                    .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        }
        verifyNoInteractions(listOrders, getOrder, acceptOrder, rejectOrder, advanceOrder);
    }

    @Test
    @DisplayName("a service token (audience oms-internal, no user) on /v1 → 401; no use case runs")
    void serviceTokenRefused() throws Exception {
        var service = jwt().jwt(j -> j.subject("service-account-oms-gateway").audience(List.of("oms-internal")));
        for (MockHttpServletRequestBuilder call : storeOrderCalls()) {
            mvc.perform(call.with(service)).andExpect(status().isUnauthorized());
        }
        verifyNoInteractions(listOrders, getOrder, acceptOrder, rejectOrder, advanceOrder);
    }

    @Test
    @DisplayName("the guard's refusal and a missing order give the same 404 body; the user reaches the use case")
    void sameNotFound() throws Exception {
        when(getOrder.get(any(), any())).thenThrow(new NotFoundException("Order not found"));
        String body = mvc.perform(get(BASE + "/" + O).with(user())).andExpect(status().isNotFound())
                .andReturn().getResponse().getContentAsString();
        assertThat(body).contains("Order not found").doesNotContain("access", "member");
        org.mockito.Mockito.verify(getOrder).get(any(), org.mockito.ArgumentMatchers.eq(UserId.of("kc-hoa")));
    }

    @Test
    @DisplayName("an unknown /v1/order path: 401 without a token, 404 with one; any other path denied")
    void unknownPaths() throws Exception {
        mvc.perform(get("/v1/order/nope")).andExpect(status().isUnauthorized());
        mvc.perform(get("/v1/order/nope").with(user())).andExpect(status().isNotFound());
        mvc.perform(get("/nope")).andExpect(status().isUnauthorized());
        mvc.perform(get("/internal/v1/order/x")).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("actuator: main port → 401 (also with a spoofed Host …:9068); management port → health and metrics pass the chain (404 in this slice), /actuator/env 401")
    void actuator() throws Exception {
        mvc.perform(get("/actuator/health").with(localPort(8068))).andExpect(status().isUnauthorized());
        mvc.perform(get("/actuator/health").with(localPort(8068)).header("Host", "orders.internal:9068"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/actuator/health").with(localPort(9068))).andExpect(status().isNotFound());
        mvc.perform(get("/actuator/metrics/order.access.denied").with(localPort(9068)))
                .andExpect(status().isNotFound());
        mvc.perform(get("/actuator/env").with(localPort(9068))).andExpect(status().isUnauthorized());
        mvc.perform(get("/actuator/heapdump").with(localPort(9068))).andExpect(status().isUnauthorized());
    }
}
