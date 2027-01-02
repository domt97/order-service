package com.dotran.oms.order.infrastructure.rest.api;

import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.core.domain.id.OrderId;
import com.dotran.oms.core.exception.NotFoundException;
import com.dotran.oms.core.logging.MdcProperties;
import com.dotran.oms.core.rest.GlobalExceptionHandler;
import com.dotran.oms.core.rest.logging.RequestLoggingProperties;
import com.dotran.oms.order.application.command.order.CancelOrderCmd;
import com.dotran.oms.order.application.command.order.ListCustomerOrdersCmd;
import com.dotran.oms.order.application.dto.order.CustomerOrderCursor;
import com.dotran.oms.order.application.dto.order.CustomerOrderPage;
import com.dotran.oms.order.application.dto.order.CustomerOrderView;
import com.dotran.oms.order.application.usecase.order.CancelOrderUseCase;
import com.dotran.oms.order.application.usecase.order.GetCustomerOrderUseCase;
import com.dotran.oms.order.application.usecase.order.ListCustomerOrdersUseCase;
import com.dotran.oms.order.domain.enums.CustomerCancelCheck;
import com.dotran.oms.order.domain.enums.OrderStatus;
import com.dotran.oms.order.domain.exception.CustomerCancelException;
import com.dotran.oms.order.domain.valueobject.DeliverySnapshot;
import com.dotran.oms.order.infrastructure.rest.exception.OrderExceptionHandler;
import com.dotran.oms.order.infrastructure.rest.mapper.CustomerOrderCursorCodec;
import com.dotran.oms.order.infrastructure.rest.mapper.CustomerOrderRestMapper;
import com.dotran.oms.order.infrastructure.security.SecurityConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.logging.LogLevel;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = CustomerOrderController.class, properties = {
        "oms.security.issuer-uri=http://idp.test/realms/oms",
        "oms.security.jwk-set-uri=http://idp.test/realms/oms/certs"
})
@Import({SecurityConfig.class, OrderExceptionHandler.class, GlobalExceptionHandler.class, MdcProperties.class,
        RequestLoggingProperties.class})
@ExtendWith(OutputCaptureExtension.class)
@DisplayName("/v1/order/me/orders, /{orderId} and /{orderId}/cancel")
class CustomerOrderControllerTest {

    private static final String LIST = "/v1/order/me/orders";
    private static final UUID CUSTOMER = UUID.randomUUID();
    private static final UUID ORDER = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-11-26T10:00:00Z");
    private static final DeliverySnapshot TO = new DeliverySnapshot("Lan Nguyen", "0901234567", "81 Zed Street", "2F",
            "W", null, "HCM", null, "VN");

    @Autowired private MockMvc mvc;
    @MockBean private ListCustomerOrdersUseCase listOrders;
    @MockBean private GetCustomerOrderUseCase getOrder;
    @MockBean private CancelOrderUseCase cancelOrder;

    private final LoggingSystem logging = LoggingSystem.get(getClass().getClassLoader());

    @AfterEach
    void putTheLevelBack() {
        logging.setLogLevel(LoggingSystem.ROOT_LOGGER_NAME, LogLevel.INFO);
    }

    private static JwtRequestPostProcessor user(String subject) {
        return jwt().jwt(j -> j.subject(subject).audience(List.of("oms-api")));
    }

    private static CustomerOrderView view(DeliverySnapshot delivery) {
        return new CustomerOrderView(ORDER, CUSTOMER, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                "Ben Thanh", "HCM01-261126-001", OrderStatus.CANCELLED, "STOCK_NOT_CONFIRMED", NOW.minusSeconds(60), null,
                null, null, NOW.minusSeconds(30), NOW.minusSeconds(20), NOW, NOW.plusSeconds(1), "VND", new BigDecimal("32000"), new BigDecimal("25000"), delivery,
                List.of(new CustomerOrderView.Line("TS-M", "Tee", null, 2, new BigDecimal("16000"),
                        new BigDecimal("32000"), "ring the bell")));
    }

    @Test
    @DisplayName("list: the token's customer and the page reach the use case; whose orders, the cursor, no delivery key at all")
    void list() throws Exception {
        CustomerOrderCursor next = new CustomerOrderCursor(NOW.minusSeconds(60), ORDER);
        when(listOrders.list(any())).thenReturn(new CustomerOrderPage(CustomerId.of(CUSTOMER), List.of(view(null)), next, NOW));

        mvc.perform(get(LIST).param("pageSize", "20").param("after", CustomerOrderCursorCodec.encode(next))
                        .with(user(CUSTOMER.toString())))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")))
                .andExpect(jsonPath("$.customerId").value(CUSTOMER.toString()))
                .andExpect(jsonPath("$.nextCursor").value(CustomerOrderCursorCodec.encode(next)))
                .andExpect(jsonPath("$.serverTime").value(NOW.toString()))
                .andExpect(jsonPath("$.orders[0].id").value(ORDER.toString()))
                .andExpect(jsonPath("$.orders[0].customerId").value(CUSTOMER.toString()))
                .andExpect(jsonPath("$.orders[0].status").value("CANCELLED"))
                .andExpect(jsonPath("$.orders[0].canCancel").value(false))
                .andExpect(jsonPath("$.orders[0].readyAt").value(NOW.minusSeconds(30).toString()))
                .andExpect(jsonPath("$.orders[0].pickedUpAt").value(NOW.minusSeconds(20).toString()))
                .andExpect(jsonPath("$.orders[0].cancelledAt").value(NOW.toString()))
                .andExpect(jsonPath("$.orders[0].endedAt").value(NOW.plusSeconds(1).toString()))
                .andExpect(jsonPath("$.orders[0].reason").value("STOCK_NOT_CONFIRMED"))
                .andExpect(jsonPath("$.orders[0].storeName").value("Ben Thanh"))
                .andExpect(jsonPath("$.orders[0].total").value(57000))
                .andExpect(jsonPath("$.orders[0].lines[0].note").value("ring the bell"))
                .andExpect(jsonPath("$.orders[0].delivery").doesNotHaveJsonPath());
        verify(listOrders).list(new ListCustomerOrdersCmd(CustomerId.of(CUSTOMER), 20, next));

        mvc.perform(get(LIST).with(user(CUSTOMER.toString()))).andExpect(status().isOk());
        verify(listOrders).list(new ListCustomerOrdersCmd(CustomerId.of(CUSTOMER), 10, null));
    }

    @Test
    @DisplayName("one order: the delivery data is in the JSON and, with everything logged, in no log line; nor is the note")
    void detail(CapturedOutput output) throws Exception {
        when(getOrder.get(CustomerId.of(CUSTOMER), OrderId.of(ORDER))).thenReturn(view(TO));
        logging.setLogLevel(LoggingSystem.ROOT_LOGGER_NAME, LogLevel.TRACE);
        String json = mvc.perform(get(LIST + "/" + ORDER).with(user(CUSTOMER.toString()))).andReturn().getResponse()
                .getContentAsString();
        logging.setLogLevel(LoggingSystem.ROOT_LOGGER_NAME, LogLevel.INFO);

        assertThat(json).contains("\"recipientName\":\"Lan Nguyen\"", "\"phone\":\"0901234567\"",
                "\"line1\":\"81 Zed Street\"", "\"itemsTotal\":32000,", "\"deliveryFee\":25000,", "\"total\":57000,");
        assertThat(output.getAll()).as("TRACE is on").contains("TRACE")
                .doesNotContain("Zed", "0901234567", "Lan Nguyen", "bell");
        // The loggers that print a response are pinned to INFO; the records must be safe without that too.
        assertThat(CustomerOrderRestMapper.toResponse(view(TO)).toString()).contains("Delivery[redacted]", "note=[redacted]")
                .doesNotContain("Zed", "0901234567", "Lan Nguyen", "bell");
    }

    @Test
    @DisplayName("no token or a service token → 401; a sub that is no UUID → 403")
    void access() throws Exception {
        for (String path : List.of(LIST, LIST + "/" + ORDER)) {
            mvc.perform(get(path)).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
            mvc.perform(get(path).with(jwt().jwt(j -> j.subject("service-account-cart-service")
                    .audience(List.of("oms-internal")).claim("azp", "cart-service")))).andExpect(status().isUnauthorized());
            mvc.perform(get(path).with(user("kc-owner"))).andExpect(status().isForbidden());
        }
        verifyNoInteractions(listOrders, getOrder);
    }

    @ParameterizedTest
    @ValueSource(strings = {"?pageSize=0", "?pageSize=21", "?pageSize=zed", "?pageSize=", "?after=", "?after=zed",
            "/zed"})
    @DisplayName("a bad page size, cursor or id → 400 that does not repeat it")
    void badInput(String suffix) throws Exception {
        String body = mvc.perform(get(LIST + suffix).with(user(CUSTOMER.toString()))).andExpect(status().isBadRequest())
                .andReturn().getResponse().getContentAsString();
        assertThat(body).contains("\"status\":400");
        assertThat(body.replaceAll("\"path\":\"[^\"]*\"", "")).doesNotContain("zed");
        verifyNoInteractions(listOrders, getOrder);
    }

    @Test
    @DisplayName("not the customer's order → 404; a lock or statement timeout → 503 ORDER_BUSY with Retry-After")
    void failures() throws Exception {
        when(getOrder.get(any(), any())).thenThrow(new NotFoundException("Order not found"));
        mvc.perform(get(LIST + "/" + ORDER).with(user(CUSTOMER.toString()))).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("Order not found"));
        when(listOrders.list(any())).thenThrow(new CannotAcquireLockException("x", new SQLException("x", "55P03")));
        mvc.perform(get(LIST).with(user(CUSTOMER.toString()))).andExpect(status().isServiceUnavailable())
                .andExpect(header().exists("Retry-After")).andExpect(jsonPath("$.code").value("ORDER_BUSY"));
    }

    private MvcResult cancel(String expectedUser) throws Exception {
        var request = post(LIST + "/" + ORDER + "/cancel").with(user(CUSTOMER.toString()));
        return mvc.perform(expectedUser == null ? request : request.header("X-Expected-User", expectedUser)).andReturn();
    }

    @Test
    @DisplayName("cancel: the token's customer, the page's and the order reach the use case; the whole order comes back")
    void cancels() throws Exception {
        when(cancelOrder.cancel(any())).thenReturn(view(TO));
        MvcResult answer = cancel(CUSTOMER.toString());
        assertThat(answer.getResponse().getStatus()).isEqualTo(200);
        assertThat(answer.getResponse().getContentAsString()).contains("\"status\":\"CANCELLED\"", "\"canCancel\":false",
                "\"customerId\":\"" + CUSTOMER + "\"", "\"line1\":\"81 Zed Street\"");
        UUID shown = UUID.randomUUID();
        cancel(shown.toString());
        verify(cancelOrder).cancel(new CancelOrderCmd(CustomerId.of(CUSTOMER), CustomerId.of(CUSTOMER), OrderId.of(ORDER)));
        verify(cancelOrder).cancel(new CancelOrderCmd(CustomerId.of(CUSTOMER), CustomerId.of(shown), OrderId.of(ORDER)));
    }

    @Test
    @DisplayName("cancel without X-Expected-User, or with one that is no UUID: 400 that does not repeat it, nothing cancelled")
    void cancelWithoutUser() throws Exception {
        for (String wrong : new String[]{null, "", "zed", "1-1-1-1-1"}) {
            MvcResult answer = cancel(wrong);
            assertThat(answer.getResponse().getStatus()).as(wrong).isEqualTo(400);
            assertThat(answer.getResponse().getContentAsString()).contains("X-Expected-User must be a UUID", "VALIDATION_FAILED")
                    .doesNotContain("zed");
        }
        verifyNoInteractions(cancelOrder);
    }

    @Test
    @DisplayName("cancel refused: 409 with its code; busy: 503; no token 401, no customer 403")
    void cancelRefused() throws Exception {
        for (CustomerCancelException refusal : List.of(CustomerCancelException.refused(CustomerCancelCheck.ACCEPTED),
                CustomerCancelException.refused(CustomerCancelCheck.REJECTED), CustomerCancelException.signedInUserChanged())) {
            when(cancelOrder.cancel(any())).thenThrow(refusal);
            MvcResult answer = cancel(CUSTOMER.toString());
            assertThat(answer.getResponse().getStatus()).isEqualTo(409);
            assertThat(answer.getResponse().getContentAsString()).contains("\"code\":\"" + refusal.getCode() + "\"");
            org.mockito.Mockito.reset(cancelOrder);
        }
        when(cancelOrder.cancel(any())).thenThrow(new CannotAcquireLockException("x", new SQLException("x", "55P03")));
        assertThat(cancel(CUSTOMER.toString()).getResponse().getStatus()).isEqualTo(503);
        org.mockito.Mockito.reset(cancelOrder);

        String path = LIST + "/" + ORDER + "/cancel";
        mvc.perform(post(path).header("X-Expected-User", CUSTOMER)).andExpect(status().isUnauthorized());
        mvc.perform(post(path).header("X-Expected-User", CUSTOMER).with(user("kc-owner"))).andExpect(status().isForbidden());
        verifyNoInteractions(cancelOrder);
    }
}
