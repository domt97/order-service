package com.dotran.oms.order.infrastructure.rest.api;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import org.springframework.context.annotation.Bean;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcBuilderCustomizer;
import com.dotran.oms.order.infrastructure.security.SecurityConfig;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.exception.NotFoundException;
import com.dotran.oms.core.logging.MdcProperties;
import com.dotran.oms.core.rest.GlobalExceptionHandler;
import com.dotran.oms.core.rest.logging.RequestLoggingProperties;
import com.dotran.oms.order.application.command.order.ListStoreOrdersCmd;
import com.dotran.oms.order.application.command.order.StoreOrderRef;
import com.dotran.oms.order.application.dto.order.StoreOrderCursor;
import com.dotran.oms.order.application.dto.order.StoreOrderList;
import com.dotran.oms.order.application.dto.order.StoreOrderPage;
import com.dotran.oms.order.application.dto.order.StoreOrderView;
import com.dotran.oms.order.application.usecase.order.AcceptOrderUseCase;
import com.dotran.oms.order.application.usecase.order.AdvanceOrderUseCase;
import com.dotran.oms.order.application.usecase.order.GetStoreOrderUseCase;
import com.dotran.oms.order.application.usecase.order.ListStoreOrdersUseCase;
import com.dotran.oms.order.application.usecase.order.RejectOrderUseCase;
import com.dotran.oms.order.domain.enums.DriverSearch;
import com.dotran.oms.order.domain.enums.OrderStatus;
import com.dotran.oms.order.domain.enums.PreparationCheck;
import com.dotran.oms.order.domain.enums.PreparationStep;
import com.dotran.oms.order.domain.enums.StoreDecisionCheck;
import com.dotran.oms.order.domain.enums.StoreRejectReason;
import com.dotran.oms.order.domain.exception.StoreDecisionException;
import com.dotran.oms.order.infrastructure.rest.exception.OrderExceptionHandler;
import com.dotran.oms.order.infrastructure.rest.mapper.StoreOrderCursorCodec;
import com.dotran.oms.order.infrastructure.rest.mapper.StoreOrderRestMapper;
import com.dotran.oms.core.exception.ValidationException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.TransactionTimedOutException;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The controller with both advices as the application loads them (oms-core's and ours), no database: paths, every 400
 * as an ErrorResponse that does not repeat the input, the 404/409/503/500 bodies, and no delivery data in the JSON.
 */
@WebMvcTest(controllers = StoreOrderController.class, properties = {
        "oms.security.issuer-uri=http://idp.test/realms/oms",
        "oms.security.jwk-set-uri=http://idp.test/realms/oms/certs"
})
@Import({StoreOrderRestMapper.class, OrderExceptionHandler.class, GlobalExceptionHandler.class, MdcProperties.class,
        RequestLoggingProperties.class, SecurityConfig.class, StoreOrderControllerTest.UserToken.class})
class StoreOrderControllerTest {

    /** The signed-in staff member of every request here (the security chains themselves: StoreOrderSecuritySliceTest). */
    static final UserId ACTOR = UserId.of("kc-hoa");

    @TestConfiguration
    static class UserToken {
        @Bean
        MockMvcBuilderCustomizer userToken() {
            return builder -> builder.defaultRequest(get("/").with(jwt().jwt(j -> j.subject(ACTOR.getValue())
                    .audience(List.of("oms-api")).claim("azp", "oms-gateway"))));
        }
    }

    private static final UUID MERCHANT = UUID.randomUUID();
    private static final UUID STORE = UUID.randomUUID();
    private static final UUID ORDER = UUID.randomUUID();
    private static final String BASE = "/v1/order/merchants/" + MERCHANT + "/stores/" + STORE + "/orders";
    private static final Instant NOW = Instant.parse("2026-11-26T10:00:00Z");

    @Autowired
    private MockMvc mvc;

    @MockBean
    private ListStoreOrdersUseCase listOrders;
    @MockBean
    private GetStoreOrderUseCase getOrder;
    @MockBean
    private AcceptOrderUseCase acceptOrder;
    @MockBean
    private RejectOrderUseCase rejectOrder;
    @MockBean
    private AdvanceOrderUseCase advanceOrder;

    private static StoreOrderView view(OrderStatus status) {
        return new StoreOrderView(ORDER, "HCM01-261126-001", status, NOW.minusSeconds(400), NOW.minusSeconds(180),
                NOW.plusSeconds(120), null, null, null, NOW.minusSeconds(60), NOW.minusSeconds(30), null, null,
                status == OrderStatus.REJECTED ? StoreRejectReason.TOO_BUSY : null,
                status == OrderStatus.CANCELLED ? "CUSTOMER_CANCELLED" : null, "VND", new BigDecimal("32000"), null,
                status == OrderStatus.PREPARING ? DriverSearch.SEARCHING : null,
                List.of(new StoreOrderView.Line("TS-M", "Tee", "M", 2, new BigDecimal("10000"), new BigDecimal("20000"), "no ice"),
                new StoreOrderView.Line("TS-L", "Tee", "L", 1, new BigDecimal("12000"), new BigDecimal("12000"), null)));
    }

    private StoreOrderRef ref() {
        return new StoreOrderRef(com.dotran.oms.core.domain.id.MerchantId.of(MERCHANT),
                com.dotran.oms.core.domain.id.StoreId.of(STORE), com.dotran.oms.core.domain.id.OrderId.of(ORDER));
    }

    private static void assertErrorResponse(MvcResult r, int status, String code, String... notEchoed)
            throws Exception {
        String body = r.getResponse().getContentAsString();
        assertThat(r.getResponse().getStatus()).as(body).isEqualTo(status);
        assertThat(r.getResponse().getContentType()).startsWith(MediaType.APPLICATION_JSON_VALUE);
        assertThat(body).contains("\"status\":" + status, "\"timestamp\"", "\"path\"", "\"error\"")
                .doesNotContain("\"type\"", "\"title\"", "\"detail\""); // never a ProblemDetail
        if (code != null) {
            assertThat(body).contains("\"code\":\"" + code + "\"");
        }
        String withoutPath = body.replaceAll("\"path\":\"[^\"]*\"", ""); // the path is the request URI
        for (String s : notEchoed) {
            assertThat(withoutPath).doesNotContain(s);
        }
    }

    @Test
    @DisplayName("list: status and pageSize reach the use case; the response has items, nextCursor and serverTime")
    void list() throws Exception {
        StoreOrderCursor next = new StoreOrderCursor(StoreOrderList.PLACED, NOW.plusSeconds(120), ORDER);
        when(listOrders.list(any())).thenReturn(new StoreOrderPage(List.of(view(OrderStatus.PLACED)), next, NOW));
        mvc.perform(get(BASE).param("status", "PLACED").param("pageSize", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(ORDER.toString()))
                .andExpect(jsonPath("$.items[0].status").value("PLACED"))
                .andExpect(jsonPath("$.items[0].acceptDueAt").value("2026-11-26T10:02:00Z"))
                .andExpect(jsonPath("$.items[0].lines[0].sku").value("TS-M"))
                .andExpect(jsonPath("$.items[0].lines[0].note").value("no ice"))
                .andExpect(jsonPath("$.items[0].lines[1].note").isEmpty())
                .andExpect(jsonPath("$.nextCursor").value(StoreOrderCursorCodec.encode(next)))
                .andExpect(jsonPath("$.serverTime").value("2026-11-26T10:00:00Z"));
        ArgumentCaptor<ListStoreOrdersCmd> cmd = ArgumentCaptor.forClass(ListStoreOrdersCmd.class);
        verify(listOrders).list(cmd.capture());
        assertThat(cmd.getValue().list()).isEqualTo(StoreOrderList.PLACED);
        assertThat(cmd.getValue().pageSize()).isEqualTo(1);
        assertThat(cmd.getValue().merchantId().getValue()).isEqualTo(MERCHANT);
        assertThat(cmd.getValue().storeId().getValue()).isEqualTo(STORE);
        assertThat(cmd.getValue().actor()).isEqualTo(ACTOR);
    }

    @Test
    @DisplayName("list: pageSize defaults to 20; a cursor of the same list is decoded and passed on")
    void listDefaults() throws Exception {
        StoreOrderCursor after = new StoreOrderCursor(StoreOrderList.ACCEPTED, NOW, ORDER);
        when(listOrders.list(any())).thenReturn(new StoreOrderPage(List.of(), null, NOW));
        mvc.perform(get(BASE).param("status", "ACCEPTED").param("after", StoreOrderCursorCodec.encode(after)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.nextCursor").doesNotExist());
        ArgumentCaptor<ListStoreOrdersCmd> cmd = ArgumentCaptor.forClass(ListStoreOrdersCmd.class);
        verify(listOrders).list(cmd.capture());
        assertThat(cmd.getValue().pageSize()).isEqualTo(20);
        assertThat(cmd.getValue().after()).isEqualTo(after);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "status=", "status=CANCELLED", "status=placed", "status=PLACED&pageSize=0",
            "status=PLACED&pageSize=51", "status=PLACED&pageSize=abc<script>", "status=PLACED&after=zz<script>",
            "status=ACCEPTED&after=CURSOR_OF_PLACED"})
    @DisplayName("list 400s: status missing, CANCELLED or unknown; pageSize 0, 51 or not a number; a bad or foreign cursor")
    void listBadInput(String query) throws Exception {
        String q = query.replace("CURSOR_OF_PLACED", StoreOrderCursorCodec.encode(
                new StoreOrderCursor(StoreOrderList.PLACED, NOW, ORDER)));
        MvcResult r = mvc.perform(get(BASE + "?" + q)).andReturn();
        assertErrorResponse(r, 400, "VALIDATION_FAILED", "<script>");
        verifyNoInteractions(listOrders);
    }

    @Test
    @DisplayName("detail: 200 without any customer or delivery field; 404 as ErrorResponse")
    void detail() throws Exception {
        when(getOrder.get(ref(), ACTOR)).thenReturn(view(OrderStatus.ACCEPTED));
        String body = mvc.perform(get(BASE + "/" + ORDER)).andExpect(status().isOk())
                .andExpect(jsonPath("$.orderNumber").value("HCM01-261126-001"))
                .andExpect(jsonPath("$.lines[0].note").value("no ice"))
                .andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain("recipient", "phone", "line1", "address", "customer", "delivery\"");

        UUID other = UUID.randomUUID();
        when(getOrder.get(new StoreOrderRef(ref().merchantId(), ref().storeId(),
                com.dotran.oms.core.domain.id.OrderId.of(other)), ACTOR)).thenThrow(new NotFoundException("Order not found"));
        assertErrorResponse(mvc.perform(get(BASE + "/" + other)).andReturn(), 404, null);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/v1/order/merchants/not-a-uuid<x>/stores/%s/orders/%s",
            "/v1/order/merchants/%s/stores/not-a-uuid<x>/orders/%s",
            "/v1/order/merchants/%s/stores/%s/orders/not-a-uuid<x>"})
    @DisplayName("a path id that is not a UUID: 400 ErrorResponse, the value not repeated")
    void badPathIds(String template) throws Exception {
        String path = template.contains("merchants/not") ? String.format(template, STORE, ORDER)
                : template.contains("stores/not") ? String.format(template, MERCHANT, ORDER)
                : String.format(template, MERCHANT, STORE);
        assertErrorResponse(mvc.perform(post(path + "/accept")).andReturn(), 400, "VALIDATION_FAILED",
                "not-a-uuid", "<x>");
        verifyNoInteractions(acceptOrder);
    }

    @Test
    @DisplayName("accept: 200 with the order; each 409 code stays a 409 (not oms-core's 422) with its code")
    void accept() throws Exception {
        when(acceptOrder.accept(ref(), ACTOR)).thenReturn(view(OrderStatus.ACCEPTED));
        mvc.perform(post(BASE + "/" + ORDER + "/accept")).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACCEPTED"))
                .andExpect(jsonPath("$.lines[0].note").value("no ice"));
        for (StoreDecisionCheck check : new StoreDecisionCheck[]{StoreDecisionCheck.WINDOW_CLOSED,
                StoreDecisionCheck.REJECTED_BY_STORE, StoreDecisionCheck.NOT_ALLOWED}) {
            StoreDecisionException ex = StoreDecisionException.accept(check);
            doThrow(ex).when(acceptOrder).accept(ref(), ACTOR);
            assertErrorResponse(mvc.perform(post(BASE + "/" + ORDER + "/accept")).andReturn(), 409, ex.getCode());
        }
    }

    @Test
    @DisplayName("reject: the code reaches the use case; 409 ORDER_ACCEPTED")
    void reject() throws Exception {
        when(rejectOrder.reject(ref(), "TOO_BUSY", ACTOR)).thenReturn(view(OrderStatus.REJECTED));
        mvc.perform(post(BASE + "/" + ORDER + "/reject").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"TOO_BUSY\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.rejectReason").value("TOO_BUSY"))
                .andExpect(jsonPath("$.lines[0].note").value("no ice"));
        when(rejectOrder.reject(ref(), "OTHER", ACTOR)).thenThrow(StoreDecisionException.reject(StoreDecisionCheck.ACCEPTED));
        assertErrorResponse(mvc.perform(post(BASE + "/" + ORDER + "/reject").contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"OTHER\"}")).andReturn(), 409, "ORDER_ACCEPTED");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "{", "{\"reason\":null}", "{}", "{\"reason\":123}", "[\"0901234567\"]",
            "{\"reason\":\"0901234567\""})
    @DisplayName("reject 400s: empty or malformed body, reason null, missing or not text: ErrorResponse, input not repeated")
    void rejectBadBody(String body) throws Exception {
        when(rejectOrder.reject(ref(), "123", ACTOR)).thenThrow(new ValidationException(
                "reason must be one of OUT_OF_STOCK, TOO_BUSY, STORE_CLOSING, OTHER"));
        MvcResult r = mvc.perform(post(BASE + "/" + ORDER + "/reject").contentType(MediaType.APPLICATION_JSON)
                .content(body)).andReturn();
        assertErrorResponse(r, 400, "VALIDATION_FAILED", "0901234567");
        if (body.equals("{\"reason\":123}")) {
            verify(rejectOrder).reject(ref(), "123", ACTOR); // Jackson coerces a number to text; the service refuses it
        } else {
            verifyNoInteractions(rejectOrder);
        }
    }

    @Test
    @DisplayName("reject with an unknown code: the service's 400 with its fixed message, the code not repeated")
    void rejectUnknownCode() throws Exception {
        when(rejectOrder.reject(ref(), "NOPE<b>", ACTOR)).thenThrow(new ValidationException(
                "reason must be one of OUT_OF_STOCK, TOO_BUSY, STORE_CLOSING, OTHER"));
        assertErrorResponse(mvc.perform(post(BASE + "/" + ORDER + "/reject").contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"NOPE<b>\"}")).andReturn(), 400, "VALIDATION_FAILED", "NOPE");
    }

    @Test
    @DisplayName("database busy (lock timeout 55P03, transaction timeout): 503 ORDER_BUSY with Retry-After: 1")
    void busy() throws Exception {
        when(acceptOrder.accept(ref(), ACTOR)).thenThrow(new CannotAcquireLockException("lock",
                new SQLException("canceling statement due to lock timeout", "55P03")));
        MvcResult r = mvc.perform(post(BASE + "/" + ORDER + "/accept"))
                .andExpect(header().string("Retry-After", "1")).andReturn();
        assertErrorResponse(r, 503, "ORDER_BUSY", "lock timeout");

        doThrow(new TransactionTimedOutException("deadline passed")).when(acceptOrder).accept(ref(), ACTOR);
        assertErrorResponse(mvc.perform(post(BASE + "/" + ORDER + "/accept")).andReturn(), 503, "ORDER_BUSY");
    }

    @Test
    @DisplayName("any other database failure: 500 with the generic body, no message or delivery data")
    void databaseFailure() throws Exception {
        when(rejectOrder.reject(ref(), "OTHER", ACTOR)).thenThrow(new DataIntegrityViolationException(
                "Failing row contains (Nguyen Van A, 0901234567)"));
        MvcResult r = mvc.perform(post(BASE + "/" + ORDER + "/reject").contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"OTHER\"}")).andReturn();
        assertErrorResponse(r, 500, null, "Nguyen", "0901234567", "Failing row");
        assertThat(r.getResponse().getContentAsString()).contains("Internal Server Error");
    }

    @Test
    @DisplayName("a wrong method is an ErrorResponse too (405, Allow kept, no code: only 400 has one)")
    void wrongMethod() throws Exception {
        MvcResult r = mvc.perform(get(BASE + "/" + ORDER + "/accept")).andReturn();
        assertErrorResponse(r, 405, null);
        assertThat(r.getResponse().getContentAsString()).doesNotContain("\"code\"");
        assertThat(r.getResponse().getHeader("Allow")).contains("POST");
    }

    @Test
    @DisplayName("neither the view nor the response prints a note (Spring MVC logs a response's text at DEBUG)")
    void noteNotPrinted() {
        StoreOrderView view = view(OrderStatus.PLACED);
        for (Object printed : new Object[]{view, new StoreOrderRestMapper().toResponse(view)}) {
            assertThat(printed.toString()).contains("sku=TS-M", "note=[redacted]", "note=null").doesNotContain("no ice");
        }
    }

    @Test
    @DisplayName("preparing and ready: each path names its step; the times and the cancel reason are in the answer")
    void preparation() throws Exception {
        when(advanceOrder.advance(ref(), PreparationStep.PREPARING, ACTOR)).thenReturn(view(OrderStatus.PREPARING));
        when(advanceOrder.advance(ref(), PreparationStep.READY, ACTOR)).thenReturn(view(OrderStatus.CANCELLED));
        mvc.perform(post(BASE + "/" + ORDER + "/prepare")).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PREPARING"))
                .andExpect(jsonPath("$.preparingAt").value("2026-11-26T09:59:00Z"))
                .andExpect(jsonPath("$.readyAt").value("2026-11-26T09:59:30Z"))
                .andExpect(jsonPath("$.driver").value("SEARCHING"))
                .andExpect(jsonPath("$.cancelReason").isEmpty());
        mvc.perform(post(BASE + "/" + ORDER + "/ready")).andExpect(status().isOk())
                .andExpect(jsonPath("$.driver").isEmpty())
                .andExpect(jsonPath("$.cancelReason").value("CUSTOMER_CANCELLED"));
    }

    @Test
    @DisplayName("preparing and ready refused: 409 with its code; an id that is no UUID: 400")
    void preparationRefused() throws Exception {
        for (PreparationCheck check : new PreparationCheck[]{PreparationCheck.NOT_ACCEPTED, PreparationCheck.REJECTED,
                PreparationCheck.CANCELLED}) {
            StoreDecisionException e = StoreDecisionException.preparation(check);
            doThrow(e).when(advanceOrder).advance(ref(), PreparationStep.READY, ACTOR);
            assertErrorResponse(mvc.perform(post(BASE + "/" + ORDER + "/ready")).andReturn(), 409, e.getCode());
        }
        assertErrorResponse(mvc.perform(post(BASE + "/not-an-id/prepare")).andReturn(), 400, null, "not-an-id");
    }

    @Test
    @DisplayName("the lists of open and ended orders are passed on with their cursor; a cursor of another list: 400")
    void newLists() throws Exception {
        StoreOrderCursor open = new StoreOrderCursor(StoreOrderList.OPEN, NOW, ORDER);
        when(listOrders.list(any())).thenReturn(new StoreOrderPage(List.of(view(OrderStatus.READY)), open, NOW));
        String next = StoreOrderCursorCodec.encode(open);
        mvc.perform(get(BASE).param("status", "OPEN").param("after", next)).andExpect(status().isOk())
                .andExpect(jsonPath("$.nextCursor").value(next));
        mvc.perform(get(BASE).param("status", "ENDED")).andExpect(status().isOk());
        assertErrorResponse(mvc.perform(get(BASE).param("status", "ENDED").param("after", next)).andReturn(), 400,
                "VALIDATION_FAILED", next);
    }
}
