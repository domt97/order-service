package com.dotran.oms.order.infrastructure.rest.api;

import com.dotran.oms.core.logging.MdcProperties;
import com.dotran.oms.core.rest.GlobalExceptionHandler;
import com.dotran.oms.core.rest.logging.RequestLoggingProperties;
import com.dotran.oms.order.application.usecase.delivery.QuoteDeliveryUseCase;
import com.dotran.oms.order.infrastructure.config.JsonOnlyConfig;
import com.dotran.oms.order.infrastructure.rest.exception.OrderExceptionHandler;
import com.dotran.oms.order.infrastructure.security.SecurityConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.logging.LogLevel;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The shipped logging settings with the root logger at TRACE: neither a good request nor a broken one leaves the address in
 * a log line (BR-ORD-15). MockMvc has no Tomcat: its loggers are covered by the pins in CoreProfileConfigTest only.
 */
@WebMvcTest(controllers = DeliveryQuoteController.class, properties = {
        "logging.level.root=TRACE",
        "oms.security.issuer-uri=http://idp.test/realms/oms",
        "oms.security.jwk-set-uri=http://idp.test/realms/oms/certs"
})
@Import({SecurityConfig.class, OrderExceptionHandler.class, GlobalExceptionHandler.class, MdcProperties.class,
        RequestLoggingProperties.class, JsonOnlyConfig.class})
@ExtendWith(OutputCaptureExtension.class)
@DisplayName("No address of a delivery quote request in the logs, root at TRACE")
class DeliveryQuoteLoggingTest {

    /** Prints the exception of a body that cannot be read: "Cannot construct instance ... from String value ('...')". */
    private static final String PINNED = "org.springframework.web.servlet.mvc.method.annotation";
    private static final String STREET = "81 Zed Street";

    @Autowired private MockMvc mvc;
    @MockBean private QuoteDeliveryUseCase quoteDelivery;

    private final LoggingSystem logging = LoggingSystem.get(getClass().getClassLoader());

    @AfterEach
    void putTheLevelsBack() {
        // Logging is per JVM: at TRACE, the next test class would print its whole configuration while it starts.
        logging.setLogLevel(LoggingSystem.ROOT_LOGGER_NAME, LogLevel.INFO);
        logging.setLogLevel(PINNED, LogLevel.INFO);
        logging.setLogLevel(PINNED + ".ExceptionHandlerExceptionResolver", LogLevel.INFO);
    }

    @Test
    @DisplayName("with the pins: nothing; with the resolver's pin lifted the text is there")
    void nothingLeaks(CapturedOutput output) throws Exception {
        for (MediaType accept : List.of(MediaType.APPLICATION_JSON, MediaType.TEXT_HTML)) {
            call("{\"address\":{\"line1\":\"" + STREET + "\",\"city\":\"HCM\",\"country\":\"VN\"},\"stores\":[]}", accept);
            call("{\"address\":\"" + STREET + "\"}", accept);
            call("{\"address\":{\"line1\":\"" + STREET + "\"", accept);
        }
        assertThat(output.getAll()).as("TRACE is on").contains("TRACE").doesNotContain("Zed");

        logging.setLogLevel(PINNED + ".ExceptionHandlerExceptionResolver", LogLevel.DEBUG);
        call("{\"address\":\"" + STREET + "\"}", MediaType.APPLICATION_JSON);
        assertThat(output.getAll()).as("the control").contains("Zed");
    }

    @Test
    @DisplayName("sent as a form by a signed-in customer: 415, and it is in no log line")
    void addressAsForm(CapturedOutput output) throws Exception {
        ResultActions answer = mvc.perform(post("/v1/order/me/delivery-quotes").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .content("line1=" + STREET.replace(' ', '+')).with(customer()));
        // First: a failed andExpect prints the request, address included.
        assertThat(output.getAll()).doesNotContain("Zed");
        answer.andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_MEDIA_TYPE"));
        call("{}", MediaType.APPLICATION_JSON);
        assertThat(output.getAll()).as("one line per request, without parameters")
                .contains("POST /v1/order/me/delivery-quotes 415").doesNotContain("Incoming Request");
    }

    @Test
    @DisplayName("put into the query string by mistake: no log line of this service has it at the shipped levels")
    void addressInTheQuery(CapturedOutput output) throws Exception {
        logging.setLogLevel(LoggingSystem.ROOT_LOGGER_NAME, LogLevel.INFO);
        ResultActions answer = mvc.perform(post("/v1/order/me/delivery-quotes?line1=81 Zed Street")
                .contentType(MediaType.APPLICATION_JSON).content("{").with(customer()));
        assertThat(output.getAll()).contains("POST /v1/order/me/delivery-quotes 400").doesNotContain("Zed");
        answer.andExpect(status().isBadRequest());
    }

    private void call(String body, MediaType accept) throws Exception {
        mvc.perform(post("/v1/order/me/delivery-quotes").contentType(MediaType.APPLICATION_JSON).content(body).accept(accept)
                .with(customer()));
    }

    private static RequestPostProcessor customer() {
        return jwt().jwt(j -> j.subject(UUID.randomUUID().toString()).audience(List.of("oms-api")));
    }
}
