package com.dotran.oms.order.infrastructure.client;

import com.dotran.oms.order.domain.valueobject.CurrencyRules;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.math.BigDecimal;
import java.util.Map;

/** {@code app.delivery-partner.mock.fees} (application-mock-delivery.yaml): one flat fee per order and currency. */
@ConfigurationProperties("app.delivery-partner.mock")
public record MockDeliveryProperties(Map<String, BigDecimal> fees) {

    public MockDeliveryProperties {
        fees = fees == null ? Map.of() : Map.copyOf(fees);
        fees.forEach((currency, fee) -> {
            int minorUnits = CurrencyRules.minorUnits(currency).orElseThrow(() -> new IllegalArgumentException(
                    "app.delivery-partner.mock.fees: not an ISO 4217 currency with minor units: " + currency));
            if (fee.signum() < 0 || fee.stripTrailingZeros().scale() > minorUnits) {
                throw new IllegalArgumentException("app.delivery-partner.mock.fees." + currency
                        + " must be 0 or more and have at most " + minorUnits + " decimals");
            }
        });
        if (fees.isEmpty()) {
            throw new IllegalArgumentException("app.delivery-partner.mock.fees: no fee is set");
        }
    }
}
