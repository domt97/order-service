package com.dotran.oms.order.infrastructure.rest.internal;

import com.dotran.oms.core.annotation.WebAdapter;
import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.order.application.command.checkout.ExpireCheckoutCmd;
import com.dotran.oms.order.application.usecase.checkout.ExpireCheckoutUseCase;
import com.dotran.oms.order.common.id.CartId;
import com.dotran.oms.order.infrastructure.rest.dto.request.ExpireCheckoutRequest;
import com.dotran.oms.order.infrastructure.rest.dto.response.CheckoutOutcomeResponse;
import com.dotran.oms.order.infrastructure.rest.mapper.CheckoutOutcomeRestMapper;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Internal endpoint for cart-service (ADR 0007): not in the public OpenAPI, not routed by oms-gateway. The caller needs a
 * service token of a client named for this path in {@code app.security.internal-access}. It may be repeated any number
 * of times.
 * Answers: 200 with the key's outcome; 400 VALIDATION_FAILED (an id that is not a UUID, a version that is missing,
 * negative, not whole or over 18 digits); 401 (no valid service token); 403 (another client); 404 the key belongs to another
 * customer; 503 ORDER_BUSY (a placement holds the key: nothing written, try again) or AUTH_UNAVAILABLE.
 */
@Hidden
@WebAdapter
@RestController
@RequestMapping("/internal/v1/order")
@RequiredArgsConstructor
public class CheckoutExpiryInternalController {

    private final ExpireCheckoutUseCase expireCheckout;
    private final CheckoutOutcomeRestMapper mapper;

    @PostMapping("/customers/{customerId}/checkouts/by-key/expire")
    public CheckoutOutcomeResponse expire(@PathVariable UUID customerId,
                                          @Valid @RequestBody ExpireCheckoutRequest request) {
        return mapper.toResponse(expireCheckout.expire(new ExpireCheckoutCmd(CustomerId.of(customerId),
                CartId.of(request.cartId()), request.cartVersion().longValueExact())));
    }
}
