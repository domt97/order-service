package com.dotran.oms.order.infrastructure.rest.api;

import com.dotran.oms.core.annotation.WebAdapter;
import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.core.domain.id.OrderId;
import com.dotran.oms.core.exception.ValidationException;
import com.dotran.oms.core.logging.LogSanitizer;
import com.dotran.oms.core.security.CurrentCustomer;
import com.dotran.oms.order.application.command.order.CancelOrderCmd;
import com.dotran.oms.order.application.command.order.ListCustomerOrdersCmd;
import com.dotran.oms.order.application.dto.order.CustomerOrderCursor;
import com.dotran.oms.order.application.usecase.order.CancelOrderUseCase;
import com.dotran.oms.order.application.usecase.order.GetCustomerOrderUseCase;
import com.dotran.oms.order.application.usecase.order.ListCustomerOrdersUseCase;
import com.dotran.oms.order.infrastructure.rest.dto.response.CustomerOrderPageResponse;
import com.dotran.oms.order.infrastructure.rest.dto.response.CustomerOrderResponse;
import com.dotran.oms.order.infrastructure.rest.mapper.CustomerOrderCursorCodec;
import com.dotran.oms.order.infrastructure.rest.mapper.CustomerOrderRestMapper;
import com.dotran.oms.order.infrastructure.security.SecurityConfig;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * The signed-in customer's own orders (BR-FUL-02) and their cancel (BR-ORD-09). The customer is the token's, never an id in the request; another
 * customer's order is the same 404 as a missing one. Query parameters are read as text and checked here, so every 400 is
 * an ErrorResponse that does not repeat the input.
 */
@SecurityRequirement(name = SecurityConfig.BEARER)
@Tag(name = "Customer orders", description = "The signed-in customer's own orders")
@WebAdapter
@RestController
@RequestMapping("/v1/order/me/orders")
@RequiredArgsConstructor
public class CustomerOrderController {

    static final int DEFAULT_PAGE_SIZE = 10;
    static final String EXPECTED_USER = "X-Expected-User";

    private final ListCustomerOrdersUseCase listOrders;
    private final GetCustomerOrderUseCase getOrder;
    private final CancelOrderUseCase cancelOrder;

    @Operation(summary = "The customer's orders, newest first", description = "One entry per store of a checkout, from the "
            + "moment the checkout was placed. Without the delivery address.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "One page, empty for a customer without orders"),
            @ApiResponse(responseCode = "400", description = "pageSize not 1..20; a cursor not from this list (code "
                    + "VALIDATION_FAILED)", content = @Content),
            @ApiResponse(responseCode = "401", description = "No or invalid token (code UNAUTHENTICATED)", content = @Content),
            @ApiResponse(responseCode = "403", description = "The account is not a customer", content = @Content),
            @ApiResponse(responseCode = "503", description = "ORDER_BUSY: try again (Retry-After); AUTH_UNAVAILABLE: the "
                    + "identity provider's keys cannot be loaded", content = @Content)})
    @GetMapping
    public CustomerOrderPageResponse list(@CurrentCustomer CustomerId customerId,
                                          @Parameter(description = "1..20, default 10")
                                          @RequestParam(required = false) String pageSize,
                                          @Parameter(description = "nextCursor of the previous page")
                                          @RequestParam(required = false) String after) {
        CustomerOrderCursor cursor = after == null ? null : CustomerOrderCursorCodec.decode(after)
                .orElseThrow(() -> new ValidationException("after is not a cursor of this list"));
        return CustomerOrderRestMapper.toResponse(
                listOrders.list(new ListCustomerOrdersCmd(customerId, pageSize(pageSize), cursor)));
    }

    @Operation(summary = "One order of the customer, with where it goes")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "The order"),
            @ApiResponse(responseCode = "400", description = "The id is not a UUID", content = @Content),
            @ApiResponse(responseCode = "401", description = "No or invalid token (code UNAUTHENTICATED)", content = @Content),
            @ApiResponse(responseCode = "403", description = "The account is not a customer", content = @Content),
            @ApiResponse(responseCode = "404", description = "No such order of this customer, or its checkout was not "
                    + "placed (yet)", content = @Content),
            @ApiResponse(responseCode = "503", description = "ORDER_BUSY: try again (Retry-After); AUTH_UNAVAILABLE: the "
                    + "identity provider's keys cannot be loaded", content = @Content)})
    @GetMapping("/{orderId}")
    public CustomerOrderResponse get(@CurrentCustomer CustomerId customerId, @PathVariable UUID orderId) {
        return CustomerOrderRestMapper.toResponse(getOrder.get(customerId, OrderId.of(orderId)));
    }

    @Operation(summary = "Cancel an order the store has not accepted", description = "Its stock goes back. Cancelling a "
            + "cancelled order answers 200 again.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Cancelled"),
            @ApiResponse(responseCode = "400", description = "The header X-Expected-User (the customer the page shows) is "
                    + "missing or not a UUID; the id is not a UUID", content = @Content),
            @ApiResponse(responseCode = "401", description = "No or invalid token (code UNAUTHENTICATED)", content = @Content),
            @ApiResponse(responseCode = "403", description = "The account is not a customer", content = @Content),
            @ApiResponse(responseCode = "404", description = "No such order of this customer, or its checkout was not "
                    + "placed (yet)", content = @Content),
            @ApiResponse(responseCode = "409", description = "ORDER_ACCEPTED (the store accepted), ORDER_REJECTED, "
                    + "SIGNED_IN_USER_CHANGED (nothing was cancelled: reload the page)", content = @Content),
            @ApiResponse(responseCode = "503", description = "ORDER_BUSY: try again (Retry-After); AUTH_UNAVAILABLE: the "
                    + "identity provider's keys cannot be loaded", content = @Content)})
    @PostMapping("/{orderId}/cancel")
    public CustomerOrderResponse cancel(@CurrentCustomer CustomerId customerId, @PathVariable UUID orderId,
                                        @RequestHeader(name = EXPECTED_USER, required = false) String expectedUser) {
        if (!LogSanitizer.isUuid(expectedUser)) {
            throw new ValidationException("The header " + EXPECTED_USER + " must be a UUID");
        }
        return CustomerOrderRestMapper.toResponse(cancelOrder.cancel(new CancelOrderCmd(customerId,
                CustomerId.of(UUID.fromString(expectedUser)), OrderId.of(orderId))));
    }

    private static int pageSize(String value) {
        if (value == null) {
            return DEFAULT_PAGE_SIZE;
        }
        try {
            int size = Integer.parseInt(value);
            if (size >= 1 && size <= ListCustomerOrdersCmd.MAX_PAGE_SIZE) {
                return size;
            }
        } catch (NumberFormatException e) {
            // answered below
        }
        throw new ValidationException("pageSize must be a number from 1 to " + ListCustomerOrdersCmd.MAX_PAGE_SIZE);
    }
}
