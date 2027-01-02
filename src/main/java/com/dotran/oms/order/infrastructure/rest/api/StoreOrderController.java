package com.dotran.oms.order.infrastructure.rest.api;

import com.dotran.oms.core.annotation.WebAdapter;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.OrderId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.exception.ValidationException;
import com.dotran.oms.core.security.CurrentUser;
import com.dotran.oms.order.application.command.order.ListStoreOrdersCmd;
import com.dotran.oms.order.application.command.order.StoreOrderRef;
import com.dotran.oms.order.application.dto.order.StoreOrderCursor;
import com.dotran.oms.order.application.dto.order.StoreOrderList;
import com.dotran.oms.order.application.usecase.order.AcceptOrderUseCase;
import com.dotran.oms.order.application.usecase.order.AdvanceOrderUseCase;
import com.dotran.oms.order.application.usecase.order.GetStoreOrderUseCase;
import com.dotran.oms.order.application.usecase.order.ListStoreOrdersUseCase;
import com.dotran.oms.order.application.usecase.order.RejectOrderUseCase;
import com.dotran.oms.order.domain.enums.PreparationStep;
import com.dotran.oms.order.infrastructure.rest.dto.request.RejectOrderRequest;
import com.dotran.oms.order.infrastructure.rest.dto.response.StoreOrderPageResponse;
import com.dotran.oms.order.infrastructure.rest.dto.response.StoreOrderResponse;
import com.dotran.oms.order.infrastructure.rest.mapper.StoreOrderCursorCodec;
import com.dotran.oms.order.infrastructure.rest.mapper.StoreOrderRestMapper;
import com.dotran.oms.order.infrastructure.security.SecurityConfig;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Set;
import java.util.UUID;

/**
 * The store's orders (BR-ORD-06, BR-ORD-08): list, detail, accept, reject, preparing, ready. Every call needs a user token (SecurityConfig, 401)
 * and an active membership covering the store ({@code StoreAccessGuard}, the same 404 as a missing order). Query
 * parameters are read as text and checked here, so every 400 is an ErrorResponse whose message never repeats the
 * input.
 */
@SecurityRequirement(name = SecurityConfig.BEARER)
@Tag(name = "Store orders", description = "A store's orders: what waits for it, what it decided, accept, reject, preparing and ready")
@WebAdapter
@RestController
@RequestMapping("/v1/order/merchants/{merchantId}/stores/{storeId}/orders")
@RequiredArgsConstructor
public class StoreOrderController {

    static final int DEFAULT_PAGE_SIZE = 20;
    private static final Set<String> LISTS = Set.of("PLACED", "OPEN", "ENDED", "ACCEPTED", "REJECTED");

    private final ListStoreOrdersUseCase listOrders;
    private final GetStoreOrderUseCase getOrder;
    private final AcceptOrderUseCase acceptOrder;
    private final RejectOrderUseCase rejectOrder;
    private final AdvanceOrderUseCase advanceOrder;
    private final StoreOrderRestMapper mapper;

    @Operation(summary = "List the store's orders",
            description = "PLACED: waiting for the store, soonest deadline first. OPEN: accepted and not ended, "
                    + "earliest accepted first. ENDED: rejected, cancelled, delivered or not delivered, latest first. "
                    + "ACCEPTED, REJECTED: exactly this status, latest decision first. Only orders whose stock was confirmed. A store the caller "
                    + "may not act for: 404. An OWNER naming a store id its merchant does not have: an empty list.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "One page"),
            @ApiResponse(responseCode = "400", description = "status missing or none of the lists; "
                    + "pageSize not 1..50; a cursor not from this list (code VALIDATION_FAILED)", content = @Content),
            @ApiResponse(responseCode = "401", description = "No or invalid token (code UNAUTHENTICATED)", content = @Content),
            @ApiResponse(responseCode = "404", description = "The caller may not act for this store",
                    content = @Content),
            @ApiResponse(responseCode = "503", description = "ORDER_BUSY: try again (Retry-After); AUTH_UNAVAILABLE: the "
                    + "identity provider's keys cannot be loaded", content = @Content)})
    @GetMapping
    public StoreOrderPageResponse list(@CurrentUser UserId actor, @PathVariable UUID merchantId,
                                       @PathVariable UUID storeId,
                                       @Parameter(description = "PLACED, OPEN, ENDED, ACCEPTED or REJECTED", required = true)
                                       @RequestParam(required = false) String status,
                                       @Parameter(description = "1..50, default 20")
                                       @RequestParam(required = false) String pageSize,
                                       @Parameter(description = "nextCursor of the previous page")
                                       @RequestParam(required = false) String after) {
        if (status == null || !LISTS.contains(status)) {
            throw new ValidationException("status must be PLACED, OPEN, ENDED, ACCEPTED or REJECTED");
        }
        StoreOrderList list = StoreOrderList.valueOf(status);
        StoreOrderCursor cursor = null;
        if (after != null) {
            cursor = StoreOrderCursorCodec.decode(after).filter(c -> c.list() == list)
                    .orElseThrow(() -> new ValidationException("after is not a cursor of this list"));
        }
        return mapper.toResponse(listOrders.list(new ListStoreOrdersCmd(MerchantId.of(merchantId),
                StoreId.of(storeId), list, pageSize(pageSize), cursor, actor)));
    }

    @Operation(summary = "One order of the store")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "The order"),
            @ApiResponse(responseCode = "400", description = "An id is not a UUID", content = @Content),
            @ApiResponse(responseCode = "404", description = "No such order for this merchant and store, its "
                    + "stock is not confirmed yet, or the caller may not act for this store", content = @Content),
            @ApiResponse(responseCode = "401", description = "No or invalid token (code UNAUTHENTICATED)", content = @Content),
            @ApiResponse(responseCode = "503", description = "ORDER_BUSY: try again (Retry-After); AUTH_UNAVAILABLE: the "
                    + "identity provider's keys cannot be loaded", content = @Content)})
    @GetMapping("/{orderId}")
    public StoreOrderResponse get(@CurrentUser UserId actor, @PathVariable UUID merchantId,
                                  @PathVariable UUID storeId, @PathVariable UUID orderId) {
        return mapper.toResponse(getOrder.get(ref(merchantId, storeId, orderId), actor));
    }

    @Operation(summary = "Accept an order", description = "Before acceptDueAt. Accepting an accepted order answers 200 "
            + "again, however far it has come since.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Accepted"),
            @ApiResponse(responseCode = "400", description = "An id is not a UUID", content = @Content),
            @ApiResponse(responseCode = "404", description = "No such order for this merchant and store, its "
                    + "stock is not confirmed yet, or the caller may not act for this store", content = @Content),
            @ApiResponse(responseCode = "409", description = "ACCEPT_WINDOW_CLOSED (the deadline passed or the order "
                    + "was rejected for it), ORDER_REJECTED (rejected by the store), ORDER_NOT_ACCEPTABLE",
                    content = @Content),
            @ApiResponse(responseCode = "401", description = "No or invalid token (code UNAUTHENTICATED)", content = @Content),
            @ApiResponse(responseCode = "503", description = "ORDER_BUSY: try again (Retry-After); AUTH_UNAVAILABLE: the "
                    + "identity provider's keys cannot be loaded", content = @Content)})
    @PostMapping("/{orderId}/accept")
    public StoreOrderResponse accept(@CurrentUser UserId actor, @PathVariable UUID merchantId,
                                     @PathVariable UUID storeId, @PathVariable UUID orderId) {
        return mapper.toResponse(acceptOrder.accept(ref(merchantId, storeId, orderId), actor));
    }

    @Operation(summary = "Reject an order", description = "Its stock is released. Also after acceptDueAt until the "
            + "order is rejected for it. Rejecting a rejected order answers 200 again with the first reason.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Rejected"),
            @ApiResponse(responseCode = "400", description = "reason missing or not OUT_OF_STOCK, TOO_BUSY, "
                    + "STORE_CLOSING or OTHER; an unreadable body; an id is not a UUID", content = @Content),
            @ApiResponse(responseCode = "404", description = "No such order for this merchant and store, its "
                    + "stock is not confirmed yet, or the caller may not act for this store", content = @Content),
            @ApiResponse(responseCode = "409", description = "ACCEPT_WINDOW_CLOSED (already rejected for the "
                    + "deadline), ORDER_ACCEPTED, ORDER_NOT_REJECTABLE", content = @Content),
            @ApiResponse(responseCode = "401", description = "No or invalid token (code UNAUTHENTICATED)", content = @Content),
            @ApiResponse(responseCode = "503", description = "ORDER_BUSY: try again (Retry-After); AUTH_UNAVAILABLE: the "
                    + "identity provider's keys cannot be loaded", content = @Content)})
    @PostMapping("/{orderId}/reject")
    public StoreOrderResponse reject(@CurrentUser UserId actor, @PathVariable UUID merchantId,
                                     @PathVariable UUID storeId, @PathVariable UUID orderId,
                                     @Valid @RequestBody RejectOrderRequest request) {
        return mapper.toResponse(rejectOrder.reject(ref(merchantId, storeId, orderId), request.reason(), actor));
    }

    @Operation(summary = "Say that an accepted order is being prepared", description = "May be skipped. An order that is "
            + "further on answers 200 unchanged.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Being prepared, or further on"),
            @ApiResponse(responseCode = "400", description = "An id is not a UUID", content = @Content),
            @ApiResponse(responseCode = "404", description = "No such order for this merchant and store, its "
                    + "stock is not confirmed yet, or the caller may not act for this store", content = @Content),
            @ApiResponse(responseCode = "409", description = "ORDER_NOT_ACCEPTED (it still waits for the store), "
                    + "ORDER_REJECTED, ORDER_CANCELLED", content = @Content),
            @ApiResponse(responseCode = "401", description = "No or invalid token (code UNAUTHENTICATED)", content = @Content),
            @ApiResponse(responseCode = "503", description = "ORDER_BUSY: try again (Retry-After); AUTH_UNAVAILABLE: the "
                    + "identity provider's keys cannot be loaded", content = @Content)})
    @PostMapping("/{orderId}/prepare")
    public StoreOrderResponse prepare(@CurrentUser UserId actor, @PathVariable UUID merchantId,
                                      @PathVariable UUID storeId, @PathVariable UUID orderId) {
        return mapper.toResponse(advanceOrder.advance(ref(merchantId, storeId, orderId), PreparationStep.PREPARING, actor));
    }

    @Operation(summary = "Say that an order is ready for the driver", description = "From ACCEPTED or PREPARING. An order "
            + "that is further on answers 200 unchanged.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Ready, or further on"),
            @ApiResponse(responseCode = "400", description = "An id is not a UUID", content = @Content),
            @ApiResponse(responseCode = "404", description = "No such order for this merchant and store, its "
                    + "stock is not confirmed yet, or the caller may not act for this store", content = @Content),
            @ApiResponse(responseCode = "409", description = "ORDER_NOT_ACCEPTED (it still waits for the store), "
                    + "ORDER_REJECTED, ORDER_CANCELLED", content = @Content),
            @ApiResponse(responseCode = "401", description = "No or invalid token (code UNAUTHENTICATED)", content = @Content),
            @ApiResponse(responseCode = "503", description = "ORDER_BUSY: try again (Retry-After); AUTH_UNAVAILABLE: the "
                    + "identity provider's keys cannot be loaded", content = @Content)})
    @PostMapping("/{orderId}/ready")
    public StoreOrderResponse ready(@CurrentUser UserId actor, @PathVariable UUID merchantId,
                                    @PathVariable UUID storeId, @PathVariable UUID orderId) {
        return mapper.toResponse(advanceOrder.advance(ref(merchantId, storeId, orderId), PreparationStep.READY, actor));
    }

    private static StoreOrderRef ref(UUID merchantId, UUID storeId, UUID orderId) {
        return new StoreOrderRef(MerchantId.of(merchantId), StoreId.of(storeId), OrderId.of(orderId));
    }

    private static int pageSize(String value) {
        if (value == null) {
            return DEFAULT_PAGE_SIZE;
        }
        try {
            int size = Integer.parseInt(value);
            if (size >= 1 && size <= ListStoreOrdersCmd.MAX_PAGE_SIZE) {
                return size;
            }
        } catch (NumberFormatException e) {
            // answered below
        }
        throw new ValidationException("pageSize must be a number from 1 to " + ListStoreOrdersCmd.MAX_PAGE_SIZE);
    }
}
