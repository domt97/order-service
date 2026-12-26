package com.dotran.oms.order.infrastructure.rest.api;

import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.core.exception.ValidationException;
import com.dotran.oms.core.logging.MdcProperties;
import com.dotran.oms.core.rest.GlobalExceptionHandler;
import com.dotran.oms.core.rest.logging.RequestLoggingProperties;
import com.dotran.oms.order.application.command.checkout.PlaceCheckoutCmd;
import com.dotran.oms.order.application.command.delivery.QuoteDeliveryCmd;
import com.dotran.oms.order.application.dto.delivery.StoreDeliveryQuote;
import com.dotran.oms.order.application.service.delivery.DeliveryQuotesBusyException;
import com.dotran.oms.order.application.service.delivery.DeliveryQuotesClosedException;
import com.dotran.oms.order.application.usecase.delivery.QuoteDeliveryUseCase;
import com.dotran.oms.order.domain.enums.DeliveryQuoteOutcome;
import com.dotran.oms.order.domain.valueobject.DeliveryFee;
import com.dotran.oms.order.infrastructure.config.JsonOnlyConfig;
import com.dotran.oms.order.infrastructure.rest.exception.OrderExceptionHandler;
import com.dotran.oms.order.infrastructure.security.SecurityConfig;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.http.MediaType;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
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

@WebMvcTest(controllers = DeliveryQuoteController.class, properties = {
        "oms.security.issuer-uri=http://idp.test/realms/oms",
        "oms.security.jwk-set-uri=http://idp.test/realms/oms/certs"
})
@Import({SecurityConfig.class, OrderExceptionHandler.class, GlobalExceptionHandler.class, MdcProperties.class,
        RequestLoggingProperties.class, JsonOnlyConfig.class})
@ExtendWith(OutputCaptureExtension.class)
@DisplayName("POST /v1/order/me/delivery-quotes")
class DeliveryQuoteControllerTest {

    private static final UUID CUSTOMER = UUID.randomUUID();
    private static final UUID MERCHANT = UUID.randomUUID();
    private static final UUID STORE = UUID.randomUUID();
    private static final String STREET = "81 Zed Street";
    private static final String BODY = ("{\"address\":{\"line1\":\"" + STREET + "\",\"line2\":\"2F\",\"ward\":\"W\",\"district\":\"D\","
            + "\"city\":\"HCM\",\"country\":\"VN\",\"postalCode\":\"700000\",\"recipientName\":\"Lan\",\"phone\":\"0901234567\"},"
            + "\"stores\":[{\"merchantId\":\"%s\",\"storeId\":\"%s\"}]}").formatted(MERCHANT, STORE);

    @Autowired private MockMvc mvc;
    @MockBean private QuoteDeliveryUseCase quoteDelivery;

    private static JwtRequestPostProcessor user(String subject) {
        return jwt().jwt(j -> j.subject(subject).audience(List.of("oms-api")));
    }

    private static MockHttpServletRequestBuilder call(String body) {
        return post("/v1/order/me/delivery-quotes").contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private static MockHttpServletRequestBuilder signedIn(String body) {
        return call(body).with(user(CUSTOMER.toString()));
    }

    @Test
    @DisplayName("the token's customer and the address go to the use case; a fee as a plain number, or a code, and nothing else")
    void answers() throws Exception {
        UUID quote = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        UUID third = UUID.randomUUID();
        when(quoteDelivery.quote(any())).thenReturn(List.of(
                StoreDeliveryQuote.quoted(STORE, quote, new DeliveryFee(new BigDecimal("3E+4"), "VND")),
                StoreDeliveryQuote.unavailable(second, DeliveryQuoteOutcome.DELIVERY_UNAVAILABLE),
                StoreDeliveryQuote.unavailable(third, DeliveryQuoteOutcome.STORE_UNAVAILABLE)));

        String json = mvc.perform(signedIn(BODY)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        assertThat(json).isEqualTo(("{\"quotes\":[{\"storeId\":\"%s\",\"quoteId\":\"%s\",\"fee\":30000,\"currency\":\"VND\"},"
                + "{\"storeId\":\"%s\",\"code\":\"DELIVERY_UNAVAILABLE\"},{\"storeId\":\"%s\",\"code\":\"STORE_UNAVAILABLE\"}]}")
                .formatted(STORE, quote, second, third));
        verify(quoteDelivery).quote(new QuoteDeliveryCmd(CustomerId.of(CUSTOMER),
                new PlaceCheckoutCmd.Address(STREET, "2F", "W", "D", "HCM", "VN", "700000"),
                List.of(new QuoteDeliveryCmd.Store(MERCHANT, STORE))));
    }

    @Test
    @DisplayName("no token or a service token → 401; a sub that is no UUID → 403, also with a broken body")
    void access() throws Exception {
        mvc.perform(call(BODY)).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        mvc.perform(call(BODY).with(jwt().jwt(j -> j.subject("service-account-cart-service")
                .audience(List.of("oms-internal")).claim("azp", "cart-service")))).andExpect(status().isUnauthorized());
        mvc.perform(call("{broken").with(user("kc-owner"))).andExpect(status().isForbidden());
        verifyNoInteractions(quoteDelivery);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "null", "[]", "{\"address\":\"" + STREET + "\"}", "{\"address\":{\"line1\":\"" + STREET + "\"",
            "{\"address\":{\"line1\":[\"" + STREET + "\"]}}", "{\"stores\":[{\"storeId\":\"" + STREET + "\"}]}"})
    @DisplayName("a body that cannot be read → 400 without its text, in the answer and in the log, also when only HTML is accepted")
    void unreadable(String body, CapturedOutput output) throws Exception {
        for (MediaType accept : List.of(MediaType.APPLICATION_JSON, MediaType.TEXT_HTML)) {
            String answer = mvc.perform(signedIn(body).accept(accept)).andExpect(status().isBadRequest())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                    .andExpect(jsonPath("$.code").value("VALIDATION_FAILED")).andReturn().getResponse().getContentAsString();
            assertThat(answer).doesNotContain("Zed");
        }
        assertThat(output.getAll()).doesNotContain("Zed");
        verifyNoInteractions(quoteDelivery);
    }

    @Test
    @DisplayName("the use case's refusals: 400, CHECKOUT_NOT_OPEN, DELIVERY_QUOTES_BUSY and ORDER_BUSY with Retry-After")
    void refusals() throws Exception {
        when(quoteDelivery.quote(any())).thenThrow(new ValidationException("address is required"));
        mvc.perform(signedIn("{}")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.error").value("address is required"));
        verify(quoteDelivery).quote(new QuoteDeliveryCmd(CustomerId.of(CUSTOMER), null, null));

        refused(new DeliveryQuotesClosedException(), "CHECKOUT_NOT_OPEN", null);
        refused(new DeliveryQuotesBusyException(), "DELIVERY_QUOTES_BUSY", "1");
        refused(new CannotAcquireLockException("x", new SQLException("x", "55P03")), "ORDER_BUSY", "1");
    }

    private void refused(RuntimeException failure, String code, String retryAfter) throws Exception {
        org.mockito.Mockito.reset(quoteDelivery);
        when(quoteDelivery.quote(any())).thenThrow(failure);
        var answer = mvc.perform(signedIn(BODY)).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value(code));
        answer.andExpect(retryAfter == null ? header().doesNotExist("Retry-After")
                : header().string("Retry-After", retryAfter));
    }
}
