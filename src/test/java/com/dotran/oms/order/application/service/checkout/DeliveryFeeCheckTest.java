package com.dotran.oms.order.application.service.checkout;

import com.dotran.oms.order.application.client.DeliveryPartnerClient;
import com.dotran.oms.order.application.command.checkout.PlaceCheckoutCmd;
import com.dotran.oms.order.application.config.DeliveryQuoteProperties;
import com.dotran.oms.order.application.dto.quote.OrderQuote;
import com.dotran.oms.order.application.repository.DeliveryQuoteRepository.ShownQuote;
import com.dotran.oms.order.domain.enums.RejectionCode;
import com.dotran.oms.order.domain.valueobject.DeliveryFee;
import com.dotran.oms.order.domain.valueobject.RejectionReason;
import com.dotran.oms.order.support.Checkouts;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import static com.dotran.oms.order.support.Checkouts.MERCHANT;
import static com.dotran.oms.order.support.Checkouts.NOW;
import static com.dotran.oms.order.support.Checkouts.STORE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@ExtendWith(OutputCaptureExtension.class)
@DisplayName("DeliveryFeeCheck: the fee at placement is the one the customer was shown (BR-PRC-03)")
class DeliveryFeeCheckTest {

    private static final PlaceCheckoutCmd CMD = Checkouts.valid().build();
    private static final PlaceCheckoutCmd.Store LINE_STORE = CMD.stores().get(0);
    private static final UUID QUOTE = LINE_STORE.quoteId();
    private static final Instant PRESSED = CMD.requestedAt();
    private static final OrderQuote STORE_QUOTE = new OrderQuote("ACTIVE", "VND", true, List.of(), List.of(), "HCM01",
            "Asia/Ho_Chi_Minh", LocalDate.of(2026, 11, 16), null, false, null, "Ben Thanh", null);
    private static final DeliveryFee NOW_25000 = vnd("25000");

    private static DeliveryFee vnd(String amount) {
        return new DeliveryFee(new BigDecimal(amount), "VND");
    }

    private static DeliveryFeeCheck.Result check(DeliveryPartnerClient.Answer answer, ShownQuote... shown) {
        DeliveryPartnerClient partner = mock(DeliveryPartnerClient.class);
        when(partner.quote(any(), any(), any(), any())).thenReturn(answer);
        return new DeliveryFeeCheck(partner,
                new DeliveryQuoteProperties(null, null, null, null, Duration.ofHours(24), null))
                .check(CMD, LINE_STORE, STORE_QUOTE, List.of(shown), Duration.ofSeconds(3));
    }

    private static ShownQuote shown(DeliveryFee fee, Instant at) {
        return new ShownQuote(QUOTE, MERCHANT, STORE, fee, at);
    }

    static Stream<Arguments> accepted() {
        return Stream.of(
                Arguments.of("shown a minute before", shown(NOW_25000, PRESSED.minusSeconds(60))),
                Arguments.of("the same amount written otherwise", shown(vnd("25000.0000"), PRESSED)),
                Arguments.of("exactly 24 h before the button was pressed", shown(NOW_25000, PRESSED.minus(Duration.ofHours(24)))),
                Arguments.of("shown again after the button was pressed", shown(NOW_25000, PRESSED.plusSeconds(3))));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("accepted")
    @DisplayName("the shown fee still holds: it is the order's fee, no reason")
    void holds(String name, ShownQuote quote) {
        assertThat(check(new DeliveryPartnerClient.Fee(NOW_25000), quote))
                .isEqualTo(new DeliveryFeeCheck.Result(NOW_25000, null));
    }

    static Stream<Arguments> refused() {
        return Stream.of(
                Arguments.of("another amount", shown(vnd("30000"), PRESSED)),
                Arguments.of("a lower fee now is a change too", shown(vnd("25001"), PRESSED)),
                Arguments.of("another currency", shown(new DeliveryFee(new BigDecimal("25000"), "USD"), PRESSED)),
                Arguments.of("24 h and 1 s old", shown(NOW_25000, PRESSED.minus(Duration.ofHours(24)).minusSeconds(1))),
                Arguments.of("another quote id", new ShownQuote(UUID.randomUUID(), MERCHANT, STORE, NOW_25000, PRESSED)),
                Arguments.of("another merchant", new ShownQuote(QUOTE, UUID.randomUUID(), STORE, NOW_25000, PRESSED)),
                Arguments.of("another store", new ShownQuote(QUOTE, MERCHANT, UUID.randomUUID(), NOW_25000, PRESSED)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("refused")
    @DisplayName("not the shown fee: DELIVERY_FEE_CHANGED with the current one; the log names the store and why, no address")
    void changed(String name, ShownQuote quote, CapturedOutput output) {
        assertThat(check(new DeliveryPartnerClient.Fee(NOW_25000), quote))
                .isEqualTo(new DeliveryFeeCheck.Result(null, RejectionReason.feeChanged(STORE, NOW_25000)));
        assertThat(output.getAll()).contains("DELIVERY_FEE_CHANGED", STORE.toString())
                .doesNotContain("Le Loi", "Nguyen", "0901234567");
    }

    @Test
    @DisplayName("no quote of this customer among the ids: DELIVERY_FEE_CHANGED")
    void unknown() {
        assertThat(check(new DeliveryPartnerClient.Fee(NOW_25000)).reason())
                .isEqualTo(RejectionReason.feeChanged(STORE, NOW_25000));
    }

    @Test
    @DisplayName("the partner does not deliver, or its fee is not in the store's currency: DELIVERY_UNAVAILABLE without a fee")
    void unavailable() {
        for (DeliveryPartnerClient.Answer answer : List.of(new DeliveryPartnerClient.Unavailable("no route"),
                new DeliveryPartnerClient.Fee(new DeliveryFee(new BigDecimal("25000"), "USD")))) {
            assertThat(check(answer, shown(NOW_25000, NOW))).isEqualTo(new DeliveryFeeCheck.Result(null,
                    RejectionReason.store(RejectionCode.DELIVERY_UNAVAILABLE, STORE)));
        }
    }
}
