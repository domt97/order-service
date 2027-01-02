package com.dotran.oms.order.infrastructure.client;

import com.dotran.oms.order.domain.valueobject.CurrencyRules;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Map;

/**
 * {@code app.delivery-partner.mock} (application-mock-delivery.yaml). {@code fees}: one flat fee per order and currency.
 * {@code available} false: no call gets through and nothing is reported. {@code refuse}: every booking is refused.
 * {@code outcome}: how every delivery ends. {@code pickUpAfter} counts from "ready", {@code deliverAfter} from the pick-up,
 * {@code pickUpWithoutReady} (null: off) from the accept.
 */
@ConfigurationProperties("app.delivery-partner.mock")
public record MockDeliveryProperties(Map<String, BigDecimal> fees, Boolean available, boolean refuse, Outcome outcome,
                                     Duration pickUpAfter, Duration deliverAfter, Duration pickUpWithoutReady) {

    public enum Outcome {
        DELIVERED, FAILED, FAILED_BEFORE_PICK_UP
    }

    public MockDeliveryProperties {
        available = available == null || available;
        outcome = outcome == null ? Outcome.DELIVERED : outcome;
        pickUpAfter = pickUpAfter == null ? Duration.ofSeconds(30) : pickUpAfter;
        deliverAfter = deliverAfter == null ? Duration.ofSeconds(60) : deliverAfter;
        if (pickUpAfter.isNegative() || deliverAfter.isNegative()
                || pickUpWithoutReady != null && pickUpWithoutReady.isNegative()) {
            throw new IllegalArgumentException("app.delivery-partner.mock: the times must be 0 or more");
        }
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
