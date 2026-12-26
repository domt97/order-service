package com.dotran.oms.order.infrastructure.rest.dto.request;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * The checkout key. {@code cartVersion} is a {@code BigDecimal} because Jackson would read 3.7 as the whole number 3,
 * another key. {@code @DecimalMax} is needed next to {@code @Digits}, whose count overflows for an exponent such as
 * 1e2147483647 and lets it pass.
 */
public record ExpireCheckoutRequest(
        @NotNull UUID cartId,
        @NotNull @PositiveOrZero @DecimalMax("999999999999999999") @Digits(integer = 18, fraction = 0)
        BigDecimal cartVersion) {
}
