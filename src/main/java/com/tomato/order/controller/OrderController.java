package com.tomato.order.controller;

import com.tomato.common.response.ApiResponse;
import com.tomato.config.OpenApiConfig;
import com.tomato.order.dto.CreateOrderRequest;
import com.tomato.order.dto.OrderResponse;
import com.tomato.order.dto.OrderStatusHistoryResponse;
import com.tomato.order.dto.UpdateOrderStatusRequest;
import com.tomato.order.service.OrderService;
import com.tomato.order.service.OrderStatusService;
import com.tomato.security.authentication.UserPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/orders")
@Tag(
        name = "Orders",
        description = "Idempotent order creation, ownership-enforced retrieval, and locked state machine transitions"
)
@SecurityRequirement(name = OpenApiConfig.BEARER_AUTH_SCHEME)
public class OrderController {

    private final OrderService orderService;
    private final OrderStatusService orderStatusService;

    public OrderController(OrderService orderService, OrderStatusService orderStatusService) {
        this.orderService = orderService;
        this.orderStatusService = orderStatusService;
    }

    @PostMapping
    @PreAuthorize("hasRole('CUSTOMER')")
    @Operation(
            summary = "Create an idempotent customer order",
            description = "CUSTOMER only. Computes item subtotals and total server-side. "
                    + "Requires a unique Idempotency-Key header. Replaying the same key with the same payload returns "
                    + "the existing order; reusing the key with a different payload returns HTTP 409. "
                    + "Submitted item names/prices are provisional Phase 2 snapshots until menu catalogue integration."
    )
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "201", description = "Order placed or idempotent replay"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "400",
                    description = "Missing/blank Idempotency-Key, validation failure, or inactive restaurant",
                    content = @Content(schema = @Schema(implementation = ApiResponse.class))
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "401",
                    description = "Unauthenticated",
                    content = @Content(schema = @Schema(implementation = ApiResponse.class))
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "403",
                    description = "Caller does not hold CUSTOMER role",
                    content = @Content(schema = @Schema(implementation = ApiResponse.class))
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "404",
                    description = "Restaurant not found",
                    content = @Content(schema = @Schema(implementation = ApiResponse.class))
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "409",
                    description = "Idempotency-Key already used with a different request payload",
                    content = @Content(schema = @Schema(implementation = ApiResponse.class))
            )
    })
    public ResponseEntity<ApiResponse<OrderResponse>> createOrder(
            @Parameter(description = "Client-generated idempotency key unique per customer", required = true)
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody CreateOrderRequest request,
            @AuthenticationPrincipal UserPrincipal principal
    ) {
        OrderService.OrderCreationResult result = orderService.createOrder(idempotencyKey, request, principal);
        return ResponseEntity.status(result.httpStatus()).body(ApiResponse.success(result.order()));
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAnyRole('CUSTOMER', 'RESTAURANT', 'ADMIN', 'RIDER')")
    @Operation(
            summary = "Get order details",
            description = "Accessible by owning CUSTOMER, owning RESTAURANT, assigned RIDER, or ADMIN. Unassigned RIDERs receive HTTP 403; non-owning customers/restaurants receive HTTP 404."
    )
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Order retrieved"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "401",
                    description = "Unauthenticated",
                    content = @Content(schema = @Schema(implementation = ApiResponse.class))
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "403",
                    description = "Role not authorized or unassigned rider",
                    content = @Content(schema = @Schema(implementation = ApiResponse.class))
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "404",
                    description = "Order not found or not owned by caller",
                    content = @Content(schema = @Schema(implementation = ApiResponse.class))
            )
    })
    public ResponseEntity<ApiResponse<OrderResponse>> getOrderById(
            @PathVariable UUID id,
            @AuthenticationPrincipal UserPrincipal principal
    ) {
        return ResponseEntity.ok(ApiResponse.success(orderService.getOrderById(id, principal)));
    }

    @GetMapping("/{id}/history")
    @PreAuthorize("hasAnyRole('CUSTOMER', 'RESTAURANT', 'ADMIN', 'RIDER')")
    @Operation(
            summary = "Get order status transition history",
            description = "Returns chronological audit entries for an order visible to the owning CUSTOMER, owning RESTAURANT, assigned RIDER, or ADMIN."
    )
    public ResponseEntity<ApiResponse<List<OrderStatusHistoryResponse>>> getOrderHistory(
            @PathVariable UUID id,
            @AuthenticationPrincipal UserPrincipal principal
    ) {
        return ResponseEntity.ok(ApiResponse.success(orderService.getOrderHistory(id, principal)));
    }

    @PostMapping("/{id}/status")
    @PreAuthorize("hasAnyRole('CUSTOMER', 'RESTAURANT', 'ADMIN', 'RIDER')")
    @Operation(
            summary = "Transition order status",
            description = "Enforces PLACED -> ACCEPTED -> READY -> PICKED_UP -> DELIVERED and cancellation policy under row-level locking. "
                    + "CUSTOMER may cancel allowed states; RESTAURANT may transition PLACED -> ACCEPTED and ACCEPTED -> READY; "
                    + "assigned RIDER may transition READY -> PICKED_UP -> DELIVERED; "
                    + "ADMIN requires an audit reason and cannot bypass payment or assignment invariants. "
                    + "Accepting an order requires successful payment eligibility (unpaid or missing payment records return HTTP 409)."
    )
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Order status updated"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "400",
                    description = "Invalid payload or missing ADMIN audit reason",
                    content = @Content(schema = @Schema(implementation = ApiResponse.class))
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "401",
                    description = "Unauthenticated",
                    content = @Content(schema = @Schema(implementation = ApiResponse.class))
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "403",
                    description = "Role cannot perform requested target transition",
                    content = @Content(schema = @Schema(implementation = ApiResponse.class))
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "404",
                    description = "Order not found or not owned by caller",
                    content = @Content(schema = @Schema(implementation = ApiResponse.class))
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "409",
                    description = "Illegal state transition, cancellation policy violation, or unpaid order acceptance",
                    content = @Content(schema = @Schema(implementation = ApiResponse.class))
            )
    })
    public ResponseEntity<ApiResponse<OrderResponse>> updateOrderStatus(
            @PathVariable UUID id,
            @Valid @RequestBody UpdateOrderStatusRequest request,
            @AuthenticationPrincipal UserPrincipal principal
    ) {
        return ResponseEntity.ok(ApiResponse.success(orderStatusService.transitionStatus(id, request, principal)));
    }
}
