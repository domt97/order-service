package com.dotran.oms.order.infrastructure.rest.api;

import com.dotran.oms.core.annotation.WebAdapter;
import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.core.security.CurrentCustomer;
import com.dotran.oms.order.application.usecase.delivery.QuoteDeliveryUseCase;
import com.dotran.oms.order.infrastructure.rest.dto.request.DeliveryQuotesRequest;
import com.dotran.oms.order.infrastructure.rest.dto.response.DeliveryQuotesResponse;
import com.dotran.oms.order.infrastructure.rest.mapper.DeliveryQuoteRestMapper;
import com.dotran.oms.order.infrastructure.security.SecurityConfig;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The signed-in customer's delivery fees. The answers and their order: oms-workspace {@code integration.md}. */
@WebAdapter
@RestController
@RequestMapping("/v1/order/me/delivery-quotes")
@RequiredArgsConstructor
@Tag(name = "Delivery quotes", description = "What delivery costs, before the checkout")
@SecurityRequirement(name = SecurityConfig.BEARER)
public class DeliveryQuoteController {

    private final QuoteDeliveryUseCase quoteDelivery;

    @Operation(summary = "The delivery fee per store", description = "One entry per store, in the order asked. The quoteId goes "
            + "with the checkout and counts for 24 hours; asking again with an unchanged fee gives the same one.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "A fee or a code per store"),
            @ApiResponse(responseCode = "400", description = "Address or stores not valid (code VALIDATION_FAILED); no value "
                    + "is repeated", content = @Content),
            @ApiResponse(responseCode = "401", description = "No or invalid token (code UNAUTHENTICATED)", content = @Content),
            @ApiResponse(responseCode = "403", description = "The account is not a customer", content = @Content),
            @ApiResponse(responseCode = "415", description = "The body is not JSON (code UNSUPPORTED_MEDIA_TYPE)", content = @Content),
            @ApiResponse(responseCode = "503", description = "CHECKOUT_NOT_OPEN; DELIVERY_QUOTES_BUSY or ORDER_BUSY: try again "
                    + "(Retry-After); AUTH_UNAVAILABLE: the identity provider's keys cannot be loaded", content = @Content)})
    // The customer comes first: a token that is no customer is 403 before the body is read.
    @PostMapping
    public DeliveryQuotesResponse quote(@CurrentCustomer CustomerId customerId,
                                        @RequestBody DeliveryQuotesRequest request) {
        return DeliveryQuoteRestMapper.toResponse(
                quoteDelivery.quote(DeliveryQuoteRestMapper.toCommand(customerId, request)));
    }
}
