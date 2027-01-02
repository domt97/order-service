package com.dotran.oms.order.infrastructure.config;

import com.dotran.oms.core.domain.id.OrderId;
import com.dotran.oms.order.application.client.DeliveryPartnerClient;
import com.dotran.oms.order.application.usecase.delivery.ApplyDeliveryReportUseCase;
import com.dotran.oms.order.domain.valueobject.DeliveryFee;
import com.dotran.oms.order.domain.valueobject.DeliverySnapshot;
import com.dotran.oms.order.infrastructure.client.MockDeliveryJob;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** With the committed application.yaml and application-mock-delivery.yaml. */
@DisplayName("Delivery partner: the mock only with its profile, no start with a setting on that needs a partner")
class DeliveryPartnerConfigTest {

    private static final String MOCK = "spring.profiles.active=mock-delivery";

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withUserConfiguration(DeliveryPartnerConfig.class);

    private static final DeliveryPartnerClient.Booking BOOKING = new DeliveryPartnerClient.Booking(
            OrderId.of(UUID.randomUUID()), "HCM01-270102-001", new DeliverySnapshot("Lan", "0901234567", "81 Zed Street",
            null, null, null, "HCM", null, "VN"), new BigDecimal("57000"), "VND");

    private static DeliveryPartnerClient.Answer ask(DeliveryPartnerClient partner, String currency) {
        return partner.quote(null, null, currency, Duration.ofSeconds(1));
    }

    @Test
    @DisplayName("as committed: it starts, and there is no fee")
    void noPartner() {
        runner.run(context -> {
            DeliveryPartnerClient partner = context.getBean(DeliveryPartnerClient.class);
            assertThat(partner.configured()).isFalse();
            assertThat(ask(partner, "VND")).isInstanceOf(DeliveryPartnerClient.Unavailable.class);
            assertThat(partner.book(BOOKING, Duration.ofSeconds(1))).isInstanceOf(DeliveryPartnerClient.Failed.class);
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"app.delivery-quotes.enabled", "app.kafka.place-checkout.enabled"})
    @DisplayName("on without a partner: no start, and the message names the setting; with the profile it starts")
    void guarded(String setting) {
        runner.withPropertyValues(setting + "=true").run(context -> assertThat(context).hasFailed()
                .getFailure().rootCause().hasMessageContaining(setting).hasMessageContaining("mock-delivery"));
        runner.withPropertyValues(setting + "=true", MOCK).run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    @DisplayName("the mock: 25,000 VND flat; another currency has no fee until one is set")
    void mock() {
        runner.withPropertyValues(MOCK).run(context -> {
            DeliveryPartnerClient partner = context.getBean(DeliveryPartnerClient.class);
            assertThat(ask(partner, "VND")).isEqualTo(
                    new DeliveryPartnerClient.Fee(new DeliveryFee(new BigDecimal("25000"), "VND")));
            assertThat(ask(partner, "USD")).isInstanceOf(DeliveryPartnerClient.Unavailable.class);
        });
        runner.withPropertyValues(MOCK, "app.delivery-partner.mock.fees.USD=1.50").run(context ->
                assertThat(ask(context.getBean(DeliveryPartnerClient.class), "USD")).isEqualTo(
                        new DeliveryPartnerClient.Fee(new DeliveryFee(new BigDecimal("1.5"), "USD"))));
    }

    @Test
    @DisplayName("the mock takes a booking, refuses it, or cannot be reached, as its settings say; a booking prints no address")
    void mockBooking() {
        runner.withPropertyValues(MOCK).run(context -> {
            DeliveryPartnerClient partner = context.getBean(DeliveryPartnerClient.class);
            assertThat(partner.configured()).isTrue();
            assertThat(partner.book(BOOKING, Duration.ofSeconds(1)))
                    .isEqualTo(new DeliveryPartnerClient.Booked("MOCK-HCM01-270102-001"));
        });
        runner.withPropertyValues(MOCK, "app.delivery-partner.mock.refuse=true").run(context ->
                assertThat(context.getBean(DeliveryPartnerClient.class).book(BOOKING, Duration.ofSeconds(1)))
                        .isInstanceOf(DeliveryPartnerClient.Refused.class));
        runner.withPropertyValues(MOCK, "app.delivery-partner.mock.available=false").run(context -> {
            DeliveryPartnerClient partner = context.getBean(DeliveryPartnerClient.class);
            assertThat(partner.book(BOOKING, Duration.ofSeconds(1))).isInstanceOf(DeliveryPartnerClient.Failed.class);
            assertThat(ask(partner, "VND")).isInstanceOf(DeliveryPartnerClient.Unavailable.class);
        });
        runner.withPropertyValues(MOCK, "app.delivery-partner.mock.deliver-after=-PT1S")
                .run(context -> assertThat(context).hasFailed());
        assertThat(BOOKING.toString()).contains(BOOKING.orderId().getValue().toString())
                .doesNotContain("Lan", "0901234567", "Zed", "57000");
    }

    @Test
    @DisplayName("the mock's reports run only with its profile")
    void mockReports() {
        ApplicationContextRunner withJob = runner.withUserConfiguration(MockDeliveryJobConfig.class)
                .withBean(NamedParameterJdbcTemplate.class, () -> Mockito.mock(NamedParameterJdbcTemplate.class))
                .withBean(ApplyDeliveryReportUseCase.class, () -> Mockito.mock(ApplyDeliveryReportUseCase.class))
                .withBean(Clock.class, Clock::systemUTC);
        withJob.run(context -> assertThat(context).hasNotFailed().doesNotHaveBean(MockDeliveryJob.class));
        withJob.withPropertyValues(MOCK).run(context -> assertThat(context).hasSingleBean(MockDeliveryJob.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"VND=-1", "VND=25000.5", "USD=1.005", "XAU=1", "dong=1"})
    @DisplayName("a fee that is negative or finer than the currency, or no currency: no start")
    void badFees(String fee) {
        runner.withPropertyValues(MOCK, "app.delivery-partner.mock.fees." + fee)
                .run(context -> assertThat(context).hasFailed());
    }
}
