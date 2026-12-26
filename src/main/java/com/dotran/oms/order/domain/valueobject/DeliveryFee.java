package com.dotran.oms.order.domain.valueobject;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * What a delivery costs. The amount always has exactly the currency's minor units (HALF_UP, BR-ORD-04), so two equal fees
 * are {@code equals} however they were written (25000 and 25000.0000), and the number never prints as {@code 2.5E+4}.
 */
public record DeliveryFee(BigDecimal amount, String currency) {

    public DeliveryFee {
        int minorUnits = CurrencyRules.minorUnits(currency).orElseThrow(() ->
                new IllegalArgumentException("A delivery fee needs an ISO 4217 currency with minor units"));
        if (amount == null || amount.signum() < 0) {
            throw new IllegalArgumentException("A delivery fee must be 0 or more");
        }
        amount = amount.setScale(minorUnits, RoundingMode.HALF_UP);
    }
}
